package cz.cvut.ear.bus2holiday.reservation.timeout;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties("app.reservation-timeout")
public record ReservationTimeoutProperties(
        String scheduledQueueKey,
        String processingQueueKey,
        String wakeupTopic,
        Duration processingLease,
        Duration retryDelay,
        Duration recoveryInterval,
        Duration reconciliationInterval,
        Redis redis) {

    public record Redis(String address, String password) {}
}
