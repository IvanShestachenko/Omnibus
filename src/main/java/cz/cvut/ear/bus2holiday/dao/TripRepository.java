package cz.cvut.ear.bus2holiday.dao;

import cz.cvut.ear.bus2holiday.model.Trip;
import cz.cvut.ear.bus2holiday.model.enums.TripStatus;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;

@Repository
public interface TripRepository extends JpaRepository<Trip, Long> {

    List<Trip> findAllByRouteIdAndDepartureDatetimeBetween(
            Long routeId, OffsetDateTime start, OffsetDateTime end);

    List<Trip> findAllByRouteIdAndDepartureDatetimeBetweenAndStatus(
            Long routeId, OffsetDateTime start, OffsetDateTime end, TripStatus status);

    List<Trip> findAllByRouteIdAndDepartureDatetimeBetweenAndStatusAndReverse(
            Long routeId, OffsetDateTime start, OffsetDateTime end, TripStatus status, boolean reverse);

    List<Trip> findByDriverId(Long driverId);

    @EntityGraph(attributePaths = {"route", "route.stops", "route.stops.terminal", "bus", "driver"})
    @Query("""
            SELECT DISTINCT t
            FROM Trip t
            JOIN t.route r
            WHERE t.departureDatetime >= :start
              AND t.departureDatetime < :end
              AND t.status = :status
              AND r.isActive = true
              AND EXISTS (
                  SELECT s1.id
                  FROM RouteStop s1, RouteStop s2
                  WHERE s1.route = r
                    AND s2.route = r
                    AND (:fromTerminalId IS NULL OR s1.terminal.id = :fromTerminalId)
                    AND (:fromCity IS NULL OR LOWER(s1.terminal.city) = :fromCity)
                    AND (:toTerminalId IS NULL OR s2.terminal.id = :toTerminalId)
                    AND (:toCity IS NULL OR LOWER(s2.terminal.city) = :toCity)
                    AND (
                        (t.reverse = false AND s1.sequenceOrder < s2.sequenceOrder)
                        OR (t.reverse = true AND s1.sequenceOrder > s2.sequenceOrder)
                    )
              )
            """)
    List<Trip> findCandidateTrips(
            @Param("start") OffsetDateTime start,
            @Param("end") OffsetDateTime end,
            @Param("status") TripStatus status,
            @Param("fromTerminalId") Long fromTerminalId,
            @Param("fromCity") String fromCity,
            @Param("toTerminalId") Long toTerminalId,
            @Param("toCity") String toCity);
}
