package cz.cvut.ear.bus2holiday.reservation.timeout;

import java.time.OffsetDateTime;

/** Outbound port for durable reservation timeout tasks. */
public interface ReservationTimeoutTaskScheduler {

    void schedule(Long reservationId, OffsetDateTime expiresAt);
}
