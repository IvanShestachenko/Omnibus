package cz.cvut.ear.bus2holiday.reservation.timeout;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

@Component("reservationTimeout")
public class ReservationTimeoutHealthIndicator implements HealthIndicator {

    private final boolean enabled;
    private final ObjectProvider<RedisReservationTimeoutTaskScheduler> scheduler;

    public ReservationTimeoutHealthIndicator(
            @Value("${app.reservation-timeout.enabled:false}") boolean enabled,
            ObjectProvider<RedisReservationTimeoutTaskScheduler> scheduler) {
        this.enabled = enabled;
        this.scheduler = scheduler;
    }

    @Override
    public Health health() {
        if (!enabled) {
            return Health.up().withDetail("enabled", false).build();
        }
        RedisReservationTimeoutTaskScheduler active = scheduler.getIfAvailable();
        if (active == null) {
            return Health.down()
                    .withDetail("enabled", true)
                    .withDetail("error", "scheduler_not_configured")
                    .build();
        }
        return active.health();
    }
}
