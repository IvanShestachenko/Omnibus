package cz.cvut.ear.bus2holiday.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import cz.cvut.ear.bus2holiday.dao.TripRepository;
import cz.cvut.ear.bus2holiday.dao.RouteRepository;
import cz.cvut.ear.bus2holiday.dao.ReservationPassengerRepository.OccupiedSeatSegment;
import cz.cvut.ear.bus2holiday.exception.ResourceNotFoundException;
import cz.cvut.ear.bus2holiday.model.Trip;
import cz.cvut.ear.bus2holiday.model.Route;
import cz.cvut.ear.bus2holiday.model.RouteStop;
import cz.cvut.ear.bus2holiday.model.Terminal;
import cz.cvut.ear.bus2holiday.model.Bus;
import cz.cvut.ear.bus2holiday.model.Reservation;
import cz.cvut.ear.bus2holiday.model.ReservationPassenger;
import cz.cvut.ear.bus2holiday.model.enums.TripStatus;
import cz.cvut.ear.bus2holiday.model.enums.ReservationStatus;
import cz.cvut.ear.bus2holiday.dto.response.TripResponse;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.Map;
import java.util.stream.Collectors;

@Service
/**
 * Trips: administrative CRUD and the passenger-facing search.
 *
 * <p>This class spans two concerns that a passenger and an administrator see very differently —
 * searching for a departure, and maintaining the schedule. They live together because both operate
 * on the {@code Trip} entity; the target structure in
 * {@code spec/markdown_design/domain_package_restructuring_design.md} separates them into a Trip
 * Search and a Fleet Management module, which is also why the search entry point is deliberately
 * self-contained.
 *
 * <p>Read-only by default: only the mutating methods open a write transaction, so a search cannot
 * accidentally flush a modified entity.
 */
@Transactional(readOnly = true)
public class TripService {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final TripRepository tripRepository;
    private final RouteRepository routeRepository;
    private final cz.cvut.ear.bus2holiday.dao.ReservationPassengerRepository reservationPassengerRepository;

    public TripService(TripRepository tripRepository, RouteRepository routeRepository,
                       cz.cvut.ear.bus2holiday.dao.ReservationPassengerRepository reservationPassengerRepository) {
        this.tripRepository = tripRepository;
        this.routeRepository = routeRepository;
        this.reservationPassengerRepository = reservationPassengerRepository;
    }

    public List<Trip> findAll() {
        return tripRepository.findAll();
    }

    public Trip findById(Long id) {
        return tripRepository
                .findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Trip not found with id: " + id));
    }

    public List<Trip> searchTrips(Long routeId, LocalDate date) {
        OffsetDateTime startOfDay = date.atStartOfDay().atOffset(ZoneOffset.UTC);
        OffsetDateTime endOfDay = date.plusDays(1).atStartOfDay().atOffset(ZoneOffset.UTC);

        return tripRepository.findAllByRouteIdAndDepartureDatetimeBetweenAndStatus(
                routeId, startOfDay, endOfDay, TripStatus.SCHEDULED);
    }

    public List<Trip> findByDriverId(Long driverId) {
        return tripRepository.findByDriverId(driverId);
    }

    @Transactional
    public Trip create(Trip trip) {
        trip.setStatus(TripStatus.SCHEDULED);
        return tripRepository.save(trip);
    }

    @Transactional
    public Trip update(Long id, Trip tripDetails) {
        Trip trip = findById(id);
        trip.setRoute(tripDetails.getRoute());
        trip.setBus(tripDetails.getBus());
        trip.setDriver(tripDetails.getDriver());
        trip.setPriceKoefficient(tripDetails.getPriceKoefficient());
        trip.setReverse(tripDetails.isReverse());
        trip.setDepartureDatetime(tripDetails.getDepartureDatetime());
        trip.setArrivalDatetime(tripDetails.getArrivalDatetime());
        return tripRepository.save(trip);
    }

    @Transactional
    public void updateStatus(Long id, TripStatus status) {
        Trip trip = findById(id);
        trip.setStatus(status);
        tripRepository.save(trip);
    }

    @Transactional
    public void delete(Long id) {
        Trip trip = findById(id);
        tripRepository.delete(trip);
    }

    public int getAvailableSeats(Long tripId) {
        Trip trip = findById(tripId);
        int totalSeats = trip.getBus().getTotalSeats();
        List<cz.cvut.ear.bus2holiday.model.RouteStop> stops = trip.getRoute().getStops();
        if (stops.size() < 2) {
            return totalSeats;
        }
        int numSegments = stops.size() - 1;
        int[] bookedCount = new int[numSegments];

        for (cz.cvut.ear.bus2holiday.model.Reservation res : trip.getReservations()) {
            if (res.getStatus()
                            != cz.cvut.ear.bus2holiday.model.enums.ReservationStatus.PENDING
                    && res.getStatus()
                            != cz.cvut.ear.bus2holiday.model.enums.ReservationStatus.CONFIRMED) {
                continue;
            }
            int start = res.getOriginRouteStop().getSequenceOrder();
            int end = res.getTargetRouteStop().getSequenceOrder();

            int startIdx = -1;
            int endIdx = -1;
            for (int i = 0; i < stops.size(); i++) {
                if (stops.get(i).getSequenceOrder() == start) {
                    startIdx = i;
                }
                if (stops.get(i).getSequenceOrder() == end) {
                    endIdx = i;
                }
            }

            if (startIdx != -1 && endIdx != -1) {
                int from = Math.min(startIdx, endIdx);
                int to = Math.max(startIdx, endIdx);
                for (int s = from; s < to; s++) {
                    bookedCount[s] += res.getPassengers().size();
                }
            }
        }

        int maxBooked = 0;
        for (int count : bookedCount) {
            if (count > maxBooked) {
                maxBooked = count;
            }
        }
        return totalSeats - maxBooked;
    }

    /**
     * Finds departures for a segment, with seat availability already resolved.
     *
     * <p>The result window is not simply "the requested day". Searching today excludes departures
     * that have already left, which on a late evening can leave a passenger with an empty page for
     * a route that runs frequently. So when the requested day yields two options or fewer, the
     * following day is included in full; otherwise it is included only up to the same clock time,
     * which keeps a busy route from burying today's departures under tomorrow's.
     *
     * <p>Occupied seats are fetched once for all candidate trips and grouped in memory rather than
     * queried per trip, because a search over a popular corridor otherwise degenerates into one
     * query per departure.
     *
     * <p>"Today" is resolved in {@code Europe/Prague} while the comparisons run in UTC: the
     * business day belongs to the operator's timezone, but instants must not.
     *
     * @param passengers required seats, defaulting to 1; must be between 1 and 20
     * @throws IllegalArgumentException if the passenger count is outside that range
     */
    public List<TripResponse> searchTripsNew(
            String fromCity,
            Long fromTerminalId,
            String toCity,
            Long toTerminalId,
            LocalDate date,
            Integer passengers) {

        int requiredSeats = passengers == null ? 1 : passengers;
        if (requiredSeats < 1 || requiredSeats > 20) {
            throw new IllegalArgumentException("Passenger count must be between 1 and 20");
        }

        LocalDate today = LocalDate.now(java.time.ZoneId.of("Europe/Prague"));
        boolean isToday = date.equals(today);

        OffsetDateTime actualTime = OffsetDateTime.now(ZoneOffset.UTC);
        OffsetDateTime startOfTodayMidnight = date.atStartOfDay().atOffset(ZoneOffset.UTC);
        OffsetDateTime endOfTodayMidnight = date.plusDays(1).atStartOfDay().atOffset(ZoneOffset.UTC);
        OffsetDateTime endOfTomorrowMidnight = date.plusDays(2).atStartOfDay().atOffset(ZoneOffset.UTC);

        Long queryFromTerminalId = (fromTerminalId != null && fromTerminalId > 0) ? fromTerminalId : null;
        String queryFromCity = (queryFromTerminalId == null && fromCity != null && !fromCity.trim().isEmpty()) ? fromCity.trim().toLowerCase() : null;

        Long queryToTerminalId = (toTerminalId != null && toTerminalId > 0) ? toTerminalId : null;
        String queryToCity = (queryToTerminalId == null && toCity != null && !toCity.trim().isEmpty()) ? toCity.trim().toLowerCase() : null;

        OffsetDateTime dbStart = isToday ? actualTime.minusDays(1) : startOfTodayMidnight.minusDays(1);
        OffsetDateTime dbEnd = endOfTomorrowMidnight;

        List<Trip> candidateTrips = tripRepository.findCandidateTrips(
                dbStart, dbEnd, TripStatus.SCHEDULED,
                queryFromTerminalId, queryFromCity,
                queryToTerminalId, queryToCity);

        Map<Long, List<OccupiedSeatSegment>> occupiedSegmentsByTrip;
        if (candidateTrips.isEmpty()) {
            occupiedSegmentsByTrip = Map.of();
        } else {
            List<Long> tripIds = candidateTrips.stream().map(Trip::getId).toList();
            occupiedSegmentsByTrip =
                    reservationPassengerRepository
                            .findSeatSegmentsForTrips(
                                    tripIds,
                                    List.of(
                                            ReservationStatus.PENDING,
                                            ReservationStatus.CONFIRMED))
                            .stream()
                            .collect(Collectors.groupingBy(OccupiedSeatSegment::getTripId));
        }

        List<TripResponse> results = new ArrayList<>();

        if (isToday) {
            // 1. Process today's options starting from actual time until the end of today
            List<TripResponse> todayResults = processCandidateTrips(
                    candidateTrips,
                    queryFromTerminalId, queryFromCity,
                    queryToTerminalId, queryToCity,
                    actualTime, endOfTodayMidnight,
                    requiredSeats,
                    occupiedSegmentsByTrip);

            results.addAll(todayResults);

            // 2. Determine if options today are 2 or fewer
            if (todayResults.size() <= 2) {
                // Output all of tomorrow's options
                List<TripResponse> tomorrowResults = processCandidateTrips(
                        candidateTrips,
                        queryFromTerminalId, queryFromCity,
                        queryToTerminalId, queryToCity,
                        endOfTodayMidnight, endOfTomorrowMidnight,
                        requiredSeats,
                        occupiedSegmentsByTrip);
                results.addAll(tomorrowResults);
            } else {
                // Output tomorrow's options only up to actual time tomorrow
                List<TripResponse> tomorrowResults = processCandidateTrips(
                        candidateTrips,
                        queryFromTerminalId, queryFromCity,
                        queryToTerminalId, queryToCity,
                        endOfTodayMidnight, actualTime.plusDays(1),
                        requiredSeats,
                        occupiedSegmentsByTrip);
                results.addAll(tomorrowResults);
            }
        } else {
            // 1. Process all options on the query date
            List<TripResponse> queryDateResults = processCandidateTrips(
                    candidateTrips,
                    queryFromTerminalId, queryFromCity,
                    queryToTerminalId, queryToCity,
                    startOfTodayMidnight, endOfTodayMidnight,
                    requiredSeats,
                    occupiedSegmentsByTrip);

            results.addAll(queryDateResults);

            // 2. Determine if options on query date are 2 or fewer
            if (queryDateResults.size() <= 2) {
                // Output all options of the next day as well
                List<TripResponse> nextDayResults = processCandidateTrips(
                        candidateTrips,
                        queryFromTerminalId, queryFromCity,
                        queryToTerminalId, queryToCity,
                        endOfTodayMidnight, endOfTomorrowMidnight,
                        requiredSeats,
                        occupiedSegmentsByTrip);
                results.addAll(nextDayResults);
            }
        }

        results.sort(Comparator.comparing(TripResponse::departureDatetime));
        return results;
    }

    private List<TripResponse> processCandidateTrips(
            List<Trip> candidateTrips,
            Long queryFromTerminalId, String queryFromCity,
            Long queryToTerminalId, String queryToCity,
            OffsetDateTime startRange, OffsetDateTime endRange,
            int requiredSeats,
            Map<Long, List<OccupiedSeatSegment>> occupiedSegmentsByTrip) {
        List<TripResponse> results = new ArrayList<>();
        for (Trip trip : candidateTrips) {
            List<RouteStop> stops = trip.getRoute().getStops();
            List<RouteStop> fromStops = new ArrayList<>();
            List<RouteStop> toStops = new ArrayList<>();

            for (RouteStop stop : stops) {
                Terminal terminal = stop.getTerminal();
                if (terminal == null) continue;

                boolean matchesFrom = false;
                if (queryFromTerminalId != null) {
                    matchesFrom = terminal.getId().equals(queryFromTerminalId);
                } else if (queryFromCity != null) {
                    matchesFrom = terminal.getCity().equalsIgnoreCase(queryFromCity);
                }
                if (matchesFrom) {
                    fromStops.add(stop);
                }

                boolean matchesTo = false;
                if (queryToTerminalId != null) {
                    matchesTo = terminal.getId().equals(queryToTerminalId);
                } else if (queryToCity != null) {
                    matchesTo = terminal.getCity().equalsIgnoreCase(queryToCity);
                }
                if (matchesTo) {
                    toStops.add(stop);
                }
            }

            RouteStop bestFStop = null;
            RouteStop bestTStop = null;

            for (RouteStop fStop : fromStops) {
                for (RouteStop tStop : toStops) {
                    if (fStop.getId().equals(tStop.getId())) continue;

                    boolean sequenceMatches = trip.isReverse() 
                            ? fStop.getSequenceOrder() > tStop.getSequenceOrder()
                            : fStop.getSequenceOrder() < tStop.getSequenceOrder();

                    if (sequenceMatches) {
                        if (bestFStop == null) {
                            bestFStop = fStop;
                            bestTStop = tStop;
                        } else {
                            if (trip.isReverse()) {
                                if (fStop.getSequenceOrder() > bestFStop.getSequenceOrder() ||
                                    (fStop.getSequenceOrder() == bestFStop.getSequenceOrder() && tStop.getSequenceOrder() < bestTStop.getSequenceOrder())) {
                                    bestFStop = fStop;
                                    bestTStop = tStop;
                                }
                            } else {
                                if (fStop.getSequenceOrder() < bestFStop.getSequenceOrder() ||
                                    (fStop.getSequenceOrder() == bestFStop.getSequenceOrder() && tStop.getSequenceOrder() > bestTStop.getSequenceOrder())) {
                                    bestFStop = fStop;
                                    bestTStop = tStop;
                                }
                            }
                        }
                    }
                }
            }

            if (bestFStop == null || bestTStop == null) {
                continue;
            }

            OffsetDateTime segmentDeparture;
            OffsetDateTime segmentArrival;

            if (!trip.isReverse()) {
                segmentDeparture = trip.getDepartureDatetime().plusMinutes(bestFStop.getDepartureOffsetMinutes());
                segmentArrival = trip.getDepartureDatetime().plusMinutes(bestTStop.getArrivalOffsetMinutes());
            } else {
                int maxOffset = 0;
                for (RouteStop stop : stops) {
                    if (stop.getDepartureOffsetMinutes() > maxOffset) {
                        maxOffset = stop.getDepartureOffsetMinutes();
                    }
                }
                segmentDeparture = trip.getDepartureDatetime().plusMinutes(maxOffset - bestFStop.getArrivalOffsetMinutes());
                segmentArrival = trip.getDepartureDatetime().plusMinutes(maxOffset - bestTStop.getDepartureOffsetMinutes());
            }

            if (segmentDeparture.compareTo(startRange) < 0 || segmentDeparture.compareTo(endRange) >= 0) {
                continue;
            }

            Bus bus = trip.getBus();
            int busTotalSeats = bus.getTotalSeats();

            Set<String> allSeats = new HashSet<>();
            try {
                JsonNode rootNode = OBJECT_MAPPER.readTree(bus.getSeatLayout());
                JsonNode categories = rootNode.path("categories");
                if (categories.isObject()) {
                    Iterator<String> fieldNames = categories.fieldNames();
                    while (fieldNames.hasNext()) {
                        String catName = fieldNames.next();
                        JsonNode seatsNode = categories.path(catName);
                        if (seatsNode.isArray()) {
                            for (JsonNode seat : seatsNode) {
                                allSeats.add(seat.asText());
                            }
                        }
                    }
                }
            } catch (Exception e) {}

            if (allSeats.size() < busTotalSeats) {
                boolean hasLetters = false;
                for (String s : allSeats) {
                    if (s.matches(".*[A-Za-z].*")) {
                        hasLetters = true;
                        break;
                    }
                }
                if (hasLetters) {
                    int rows = 14;
                    int seatsPerRow = 4;
                    try {
                        JsonNode rootNode = OBJECT_MAPPER.readTree(bus.getSeatLayout());
                        if (rootNode.has("rows")) rows = rootNode.get("rows").asInt();
                        if (rootNode.has("seatsPerRow")) seatsPerRow = rootNode.get("seatsPerRow").asInt();
                    } catch (Exception e) {}

                    char[] letters = {'A', 'B', 'C', 'D', 'E', 'F', 'G', 'H'};
                    for (int r = 1; r <= rows; r++) {
                        for (int c = 0; c < seatsPerRow; c++) {
                            if (allSeats.size() >= busTotalSeats) break;
                            String seatNum = r + "" + letters[c];
                            allSeats.add(seatNum);
                        }
                    }
                } else {
                    for (int i = 1; i <= busTotalSeats; i++) {
                        allSeats.add(String.valueOf(i));
                    }
                }
            }

            int queryStart = bestFStop.getSequenceOrder();
            int queryEnd = bestTStop.getSequenceOrder();

            int minQuery = Math.min(queryStart, queryEnd);
            int maxQuery = Math.max(queryStart, queryEnd);

            Set<String> occupiedSeats =
                    occupiedSegmentsByTrip
                            .getOrDefault(trip.getId(), List.of())
                            .stream()
                            .filter(
                                    segment -> {
                                        int segmentMin =
                                                Math.min(
                                                        segment.getOriginOrder(),
                                                        segment.getTargetOrder());
                                        int segmentMax =
                                                Math.max(
                                                        segment.getOriginOrder(),
                                                        segment.getTargetOrder());
                                        return segmentMin < maxQuery && minQuery < segmentMax;
                                    })
                            .map(OccupiedSeatSegment::getSeatNumber)
                            .collect(Collectors.toSet());

            List<String> availableList = new ArrayList<>(allSeats);
            availableList.removeAll(occupiedSeats);
            if (availableList.size() < requiredSeats) {
                continue;
            }

            // Sort natural/alphabetic order
            availableList.sort((s1, s2) -> {
                try {
                    return Integer.compare(Integer.parseInt(s1), Integer.parseInt(s2));
                } catch (Exception e) {
                    return s1.compareTo(s2);
                }
            });

            List<String> occupiedList = new ArrayList<>(occupiedSeats);
            occupiedList.sort((s1, s2) -> {
                try {
                    return Integer.compare(Integer.parseInt(s1), Integer.parseInt(s2));
                } catch (Exception e) {
                    return s1.compareTo(s2);
                }
            });

            String driverName = trip.getDriver() != null
                    ? trip.getDriver().getFirstName() + " " + trip.getDriver().getLastName()
                    : null;

            BigDecimal segmentPrice = bestTStop.getBasePriceFromOrigin()
                    .subtract(bestFStop.getBasePriceFromOrigin())
                    .abs()
                    .multiply(trip.getPriceKoefficient());

            String busName = bus.getManufacturer() + " " + bus.getModel();

            results.add(new TripResponse(
                    trip.getId(),
                    trip.getRoute().getId(),
                    trip.getRoute().getName(),
                    bus.getRegistrationNumber(),
                    busName,
                    bus.getSeatLayout(),
                    bestFStop.getTerminal().getName(),
                    bestTStop.getTerminal().getName(),
                    segmentDeparture,
                    segmentArrival,
                    segmentPrice,
                    trip.getStatus(),
                    driverName,
                    availableList,
                    occupiedList,
                    trip.isReverse()
            ));
        }
        return results;
    }
}
