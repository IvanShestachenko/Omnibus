package cz.cvut.ear.bus2holiday.service;

import cz.cvut.ear.bus2holiday.dao.*;
import cz.cvut.ear.bus2holiday.dto.request.CreateReservationRequest;
import cz.cvut.ear.bus2holiday.dto.request.PassengerSeatRequest;
import cz.cvut.ear.bus2holiday.dto.request.ReservationRequest;
import cz.cvut.ear.bus2holiday.exception.CancellationNotAllowedException;
import cz.cvut.ear.bus2holiday.exception.ForbiddenException;
import cz.cvut.ear.bus2holiday.exception.ReservationNotFoundException;
import cz.cvut.ear.bus2holiday.exception.SeatUnavailableException;
import cz.cvut.ear.bus2holiday.model.*;
import cz.cvut.ear.bus2holiday.model.enums.CancelReason;
import cz.cvut.ear.bus2holiday.model.enums.PaymentStatus;
import cz.cvut.ear.bus2holiday.model.enums.ReservationStatus;
import cz.cvut.ear.bus2holiday.reservation.timeout.ReservationTimeoutRequestedEvent;

import jakarta.persistence.EntityNotFoundException;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

@Service
/**
 * Booking of seats for a segment of a trip.
 *
 * <p>A seat is not booked for a whole trip but for a range of stops, so the same physical seat can
 * legitimately be sold several times on one departure as long as the segments do not overlap. Every
 * availability decision therefore compares travel positions rather than trip identity.
 *
 * <h2>Why the locking is explicit</h2>
 *
 * Two passengers selecting the same seat at the same moment would both read it as free and both
 * insert, because nothing in the schema forbids the second row — overlap is a property of a range,
 * not a unique key. The check therefore takes a PostgreSQL advisory lock per seat before reading
 * the existing passengers, which serialises the read-decide-insert sequence for that seat only,
 * leaving bookings for other seats fully concurrent.
 *
 * <p>Locks are acquired in a sorted order (see the {@code TreeSet} in
 * {@link #createReservation(ReservationRequest)}), so two multi-seat bookings that share seats can
 * never take them in opposite orders and deadlock.
 *
 * <p>Corrupt or unreadable segment data fails closed — a seat that cannot be proven free is treated
 * as taken, since double-selling a seat is worse than refusing a booking.
 *
 * <p>A new reservation is {@code PENDING}, not confirmed: the seat is held only until the payment
 * deadline scheduled by
 * {@link cz.cvut.ear.bus2holiday.reservation.timeout.ReservationTimeoutTaskScheduler}, and is
 * confirmed later by the payment CDC event.
 */
public class ReservationService {

    private final ReservationRepository reservationRepo;
    private final ReservationPassengerRepository passengerRepo;
    private final TripRepository tripRepo;
    private final UserRepository userRepo;
    private final RouteStopRepository routeStopRepo;
    private final PaymentRepository paymentRepo;
    private final PaymentRefundCommandService refundCommandService;
    private final ApplicationEventPublisher eventPublisher;

    public ReservationService(
            ReservationRepository reservationRepo,
            ReservationPassengerRepository passengerRepo,
            TripRepository tripRepo,
            UserRepository userRepo,
            RouteStopRepository routeStopRepo,
            PaymentRepository paymentRepo,
            PaymentRefundCommandService refundCommandService,
            ApplicationEventPublisher eventPublisher) {
        this.reservationRepo = reservationRepo;
        this.passengerRepo = passengerRepo;
        this.tripRepo = tripRepo;
        this.userRepo = userRepo;
        this.routeStopRepo = routeStopRepo;
        this.paymentRepo = paymentRepo;
        this.refundCommandService = refundCommandService;
        this.eventPublisher = eventPublisher;
    }

    @Transactional
    public Reservation createReservation(Long userId, CreateReservationRequest request) {
        return createReservation(
                new ReservationRequest(
                        userId,
                        request.tripId(),
                        request.fromStopOrder(),
                        request.toStopOrder(),
                        request.passengers()
                )
        );
    }

    @Transactional
    public Reservation createReservation(ReservationRequest request) {
        if (request.passengers() == null || request.passengers().isEmpty()) {
            throw new IllegalArgumentException("Reservation must have at least one passenger");
        }

        // 1. In-memory validation of request structure (No DB calls)
        int fromStopOrder = request.fromStopOrder();
        int toStopOrder = request.toStopOrder();

        Set<String> requestedSeats = new TreeSet<>();
        for (PassengerSeatRequest psr : request.passengers()) {
            // Validate name formats
            validatePassengerName(psr.firstName(), psr.lastName());

            // Validate seat number presence
            String seat = psr.seatNumber();
            if (seat == null || seat.trim().isEmpty()) {
                throw new IllegalArgumentException("Seat number cannot be empty");
            }

            // Validate seat uniqueness within request
            if (!requestedSeats.add(seat)) {
                throw new IllegalArgumentException("Duplicate seat number in reservation request: " + seat);
            }
        }

        // 2. Database validation & Entity loading
        User user =
                userRepo.findById(request.userId())
                        .orElseThrow(
                                () ->
                                        new EntityNotFoundException(
                                                "User not found: " + request.userId()));
        Trip trip =
                tripRepo.findById(request.tripId())
                        .orElseThrow(
                                () ->
                                        new EntityNotFoundException(
                                                "Trip not found: " + request.tripId()));

        RouteStop originStop =
                routeStopRepo
                        .findByRouteIdAndSequenceOrder(trip.getRoute().getId(), fromStopOrder)
                        .orElseThrow(() -> new EntityNotFoundException("Origin RouteStop not found"));

        RouteStop targetStop =
                routeStopRepo
                        .findByRouteIdAndSequenceOrder(trip.getRoute().getId(), toStopOrder)
                        .orElseThrow(() -> new EntityNotFoundException("Target RouteStop not found"));

        validateTravelSegment(trip, originStop, targetStop);

        // 3. Layout validation (uses loaded bus layout, in-memory)
        Set<String> validSeats = getValidSeatsForBus(trip.getBus());
        for (String seat : requestedSeats) {
            if (!validSeats.contains(seat)) {
                throw new IllegalArgumentException("Seat " + seat + " does not exist in the bus layout");
            }
        }

        // 4. Concurrency lock and seat availability checks (DB calls)
        for (String seat : requestedSeats) {
            if (!isSeatAvailable(trip, seat, originStop, targetStop)) {
                throw new SeatUnavailableException(
                        "Seat " + seat + " is not available for the selected segment.");
            }
        }

        Reservation reservation = new Reservation();
        reservation.setUser(user);
        reservation.setTrip(trip);
        reservation.setOriginRouteStop(originStop);
        reservation.setTargetRouteStop(targetStop);
        reservation.setStatus(ReservationStatus.PENDING);
        reservation.setBookingReference(UUID.randomUUID().toString().substring(0, 8).toUpperCase());

        BigDecimal basePrice = targetStop.getBasePriceFromOrigin()
                .subtract(originStop.getBasePriceFromOrigin())
                .abs();

        BigDecimal segmentDistance = targetStop.getDistanceFromOrigin()
                .subtract(originStop.getDistanceFromOrigin())
                .abs();

        BigDecimal totalAmount = BigDecimal.ZERO;
        Set<ReservationPassenger> passengers = new HashSet<>();

        for (PassengerSeatRequest psr : request.passengers()) {
            ReservationPassenger passenger = new ReservationPassenger();
            passenger.setReservation(reservation);
            passenger.setFirstName(psr.firstName());
            passenger.setLastName(psr.lastName());
            passenger.setCheckedIn(false);
            passenger.setSeatNumber(psr.seatNumber());

            BigDecimal passengerPrice = basePrice.multiply(trip.getPriceKoefficient());
            if (isPanoramicSeat(trip.getBus(), psr.seatNumber())) {
                BigDecimal surcharge = segmentDistance.multiply(new BigDecimal("0.004"))
                        .setScale(2, RoundingMode.HALF_UP);
                passengerPrice = passengerPrice.add(surcharge);
            }

            totalAmount = totalAmount.add(passengerPrice);
            passengers.add(passenger);
        }

        reservation.setTotalAmount(totalAmount);
        reservation.setPassengers(passengers);

        Reservation saved = reservationRepo.saveAndFlush(reservation);
        if (saved.getCreatedAt() == null) {
            throw new IllegalStateException("Reservation creation timestamp was not generated");
        }

        eventPublisher.publishEvent(
                new ReservationTimeoutRequestedEvent(
                        saved.getId(),
                        saved.getCreatedAt().plus(ReservationPaymentPolicy.PAYMENT_WINDOW)));
        return saved;
    }

    @Transactional(readOnly = true)
    public List<Reservation> findByUserId(Long userId) {
        return reservationRepo.findByUserId(userId);
    }

    @Transactional
    public Reservation findById(Long id) {
        return reservationRepo.findById(id).orElseThrow(() -> new ReservationNotFoundException(id));
    }

    @Transactional
    public void cancelReservation(Long reservationId, Long currentUserId) {
        Reservation reservation =
                reservationRepo
                        .findByIdForUpdate(reservationId)
                        .orElseThrow(() -> new ReservationNotFoundException(reservationId));

        if (!reservation.getUser().getId().equals(currentUserId)) {
            throw new ForbiddenException("User is not authorized to cancel this reservation");
        }

        if (reservation.getStatus() == ReservationStatus.CANCELLED) {
            refundCommandService.enqueueAfterCancellation(reservationId);
            return;
        }

        if (reservation.getStatus() != ReservationStatus.PENDING
                && reservation.getStatus() != ReservationStatus.CONFIRMED) {
            throw new CancellationNotAllowedException(
                    "Reservation cannot be cancelled in " + reservation.getStatus() + " state");
        }

        Trip trip = reservation.getTrip();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        OffsetDateTime departureTime = trip.getDepartureDatetime();

        long minutesUntilDeparture = ChronoUnit.MINUTES.between(now, departureTime);

        if (minutesUntilDeparture < 15) {
            throw new CancellationNotAllowedException(
                    "Cancellation is not possible less than 15 minutes before departure");
        }

        cancelOrRefundPayments(reservationId);
        reservation.setStatus(ReservationStatus.CANCELLED);
        reservation.setCancelReason(CancelReason.USER_INITIATED);
        reservationRepo.save(reservation);
        refundCommandService.enqueueAfterCancellation(reservationId);
    }

    private void validateTravelSegment(
            Trip trip, RouteStop originStop, RouteStop targetStop) {
        if (travelPosition(trip, originStop) >= travelPosition(trip, targetStop)) {
            throw new IllegalArgumentException("Invalid stops selected for the segment");
        }
    }

    /**
     * Whether {@code seatNumber} is free for the requested segment.
     *
     * <p>Takes the per-seat advisory lock before reading, so the answer stays true until the caller
     * commits. Callers must already hold the enclosing transaction — the lock is released with it.
     *
     * <p>Availability is decided by segment overlap, not by presence: an existing passenger who
     * leaves at or before the requested boarding stop, or boards at or after the requested exit,
     * does not conflict.
     */
    private boolean isSeatAvailable(
            Trip trip,
            String seatNumber,
            RouteStop requestedOrigin,
            RouteStop requestedTarget) {
        int requestedFromPosition = travelPosition(trip, requestedOrigin);
        int requestedToPosition = travelPosition(trip, requestedTarget);

        // Every transaction acquires seat locks in the sorted order established by TreeSet above.
        passengerRepo.acquireAdvisoryLockForSeat(trip.getId(), seatNumber);

        List<ReservationPassenger> existingPassengers =
                passengerRepo.findActivePassengersByTripAndSeat(trip.getId(), seatNumber);

        if (existingPassengers.isEmpty()) {
            return true;
        }

        for (ReservationPassenger passenger : existingPassengers) {
            Reservation existingRes = passenger.getReservation();
            int existingFromPosition =
                    travelPosition(trip, existingRes.getOriginRouteStop());
            int existingToPosition =
                    travelPosition(trip, existingRes.getTargetRouteStop());

            // Corrupt active segments fail closed instead of making the seat appear available.
            if (existingFromPosition >= existingToPosition) {
                return false;
            }

            boolean overlaps =
                    requestedFromPosition < existingToPosition
                            && existingFromPosition < requestedToPosition;
            if (overlaps) {
                return false;
            }
        }

        return true;
    }

    private int travelPosition(Trip trip, RouteStop stop) {
        int sequenceOrder = stop.getSequenceOrder();
        return trip.isReverse() ? -sequenceOrder : sequenceOrder;
    }

    private void cancelOrRefundPayments(Long reservationId) {
        List<Payment> payments = paymentRepo.findByReservationId(reservationId);
        boolean changed = false;

        for (Payment payment : payments) {
            if (payment.getStatus() == PaymentStatus.COMPLETED) {
                payment.setStatus(PaymentStatus.REFUNDED);
                payment.setGatewayResponse("{\"status\":\"refunded\",\"mock\":true}");
                changed = true;
            } else if (payment.getStatus() == PaymentStatus.PENDING) {
                payment.setStatus(PaymentStatus.CANCELLED);
                payment.setGatewayResponse("{\"status\":\"cancelled\",\"mock\":true}");
                changed = true;
            }
        }

        if (changed) {
            paymentRepo.saveAll(payments);
        }
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper OBJECT_MAPPER = new com.fasterxml.jackson.databind.ObjectMapper();
    private static final java.util.regex.Pattern NAME_PART_PATTERN = java.util.regex.Pattern.compile("^[\\p{L}'-]{2,}$");

    private void validatePassengerName(String firstName, String lastName) {
        if (firstName == null || firstName.trim().isEmpty()) {
            throw new IllegalArgumentException("First name cannot be empty");
        }
        if (lastName == null || lastName.trim().isEmpty()) {
            throw new IllegalArgumentException("Last name cannot be empty");
        }

        if (!NAME_PART_PATTERN.matcher(firstName.trim()).matches()) {
            throw new IllegalArgumentException("First name contains invalid characters or is too short: " + firstName);
        }

        String[] lastNameParts = lastName.trim().split("\\s+");
        for (String part : lastNameParts) {
            if (!NAME_PART_PATTERN.matcher(part).matches()) {
                throw new IllegalArgumentException("Last name contains invalid part: " + part);
            }
        }
    }

    private Set<String> getValidSeatsForBus(Bus bus) {
        int busTotalSeats = bus.getTotalSeats();
        Set<String> allSeats = new HashSet<>();
        try {
            com.fasterxml.jackson.databind.JsonNode rootNode = OBJECT_MAPPER.readTree(bus.getSeatLayout());
            com.fasterxml.jackson.databind.JsonNode categories = rootNode.path("categories");
            if (categories.isObject()) {
                java.util.Iterator<String> fieldNames = categories.fieldNames();
                while (fieldNames.hasNext()) {
                    String catName = fieldNames.next();
                    com.fasterxml.jackson.databind.JsonNode seatsNode = categories.path(catName);
                    if (seatsNode.isArray()) {
                        for (com.fasterxml.jackson.databind.JsonNode seat : seatsNode) {
                            allSeats.add(seat.asText());
                        }
                    }
                }
            }
        } catch (Exception e) {
            // Log or fallback
        }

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
                    com.fasterxml.jackson.databind.JsonNode rootNode = OBJECT_MAPPER.readTree(bus.getSeatLayout());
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
        return allSeats;
    }

    private boolean isPanoramicSeat(Bus bus, String seatNumber) {
        try {
            com.fasterxml.jackson.databind.JsonNode root = OBJECT_MAPPER.readTree(bus.getSeatLayout());
            com.fasterxml.jackson.databind.JsonNode categories = root.path("categories");
            if (categories.isObject()) {
                com.fasterxml.jackson.databind.JsonNode panoramic = categories.path("PANORAMIC");
                if (panoramic.isArray()) {
                    for (com.fasterxml.jackson.databind.JsonNode node : panoramic) {
                        if (node.asText().equals(seatNumber)) {
                            return true;
                        }
                    }
                }
            }
        } catch (Exception e) {
            // Fallback
        }
        return false;
    }
}
