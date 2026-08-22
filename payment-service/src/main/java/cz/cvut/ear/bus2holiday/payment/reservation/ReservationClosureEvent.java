package cz.cvut.ear.bus2holiday.payment.reservation;

import cz.cvut.ear.bus2holiday.payment.core.ReservationStatus;

import java.time.OffsetDateTime;
import java.util.Objects;

public record ReservationClosureEvent(
        Long reservationId,
        ReservationStatus status,
        OffsetDateTime closedAt) {

    public ReservationClosureEvent {
        if (reservationId == null || reservationId <= 0) {
            throw new IllegalArgumentException("Reservation ID must be positive");
        }
        Objects.requireNonNull(status, "Reservation status must be present");
        if (status != ReservationStatus.TIMED_OUT
                && status != ReservationStatus.CANCELLED) {
            throw new IllegalArgumentException(
                    "Reservation status does not close payment processing: " + status);
        }
        Objects.requireNonNull(closedAt, "Reservation closure time must be present");
    }
}
