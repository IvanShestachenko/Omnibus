package cz.cvut.ear.bus2holiday.payment.reservation;

import java.time.OffsetDateTime;

public record ReservationTimedOutEvent(Long reservationId, OffsetDateTime timedOutAt) {}
