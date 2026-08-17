package cz.cvut.ear.bus2holiday.reservation.timeout;

import java.time.OffsetDateTime;

/** Requests durable timeout registration after the reservation transaction commits. */
public record ReservationTimeoutRequestedEvent(Long reservationId, OffsetDateTime expiresAt) {}
