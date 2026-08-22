package cz.cvut.ear.bus2holiday.reservation.timeout;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;

@Component
@ConditionalOnProperty(
        prefix = "app.reservation-timeout",
        name = "enabled",
        havingValue = "false",
        matchIfMissing = true)
public class DisabledReservationTimeoutTaskScheduler implements ReservationTimeoutTaskScheduler {

    @Override
    public void schedule(Long reservationId, OffsetDateTime expiresAt) {
        // Bare local and unit-test contexts intentionally do not require Redis. Compose and
        // Kubernetes explicitly enable the durable scheduler.
    }
}
