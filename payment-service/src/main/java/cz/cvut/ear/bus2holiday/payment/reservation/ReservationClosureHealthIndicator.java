package cz.cvut.ear.bus2holiday.payment.reservation;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

@Component("reservationClosures")
public class ReservationClosureHealthIndicator implements HealthIndicator {

    private final boolean enabled;
    private final ConcurrentMap<RecordKey, Failure> failures = new ConcurrentHashMap<>();

    public ReservationClosureHealthIndicator(
            @Value("${payment.reservations.enabled:false}") boolean enabled) {
        this.enabled = enabled;
    }

    public void processingSucceeded(ConsumerRecord<byte[], byte[]> record) {
        failures.remove(RecordKey.from(record));
    }

    public void processingFailed(
            ConsumerRecord<byte[], byte[]> record, Exception exception) {
        RecordKey key = RecordKey.from(record);
        failures.put(key, new Failure(key, exception.getClass().getSimpleName()));
    }

    @Override
    public Health health() {
        if (!enabled) {
            return Health.up().withDetail("enabled", false).build();
        }
        Failure current =
                failures.values().stream()
                        .min(Comparator.comparing((Failure failure) -> failure.key().topic())
                                .thenComparingInt(failure -> failure.key().partition())
                                .thenComparingLong(failure -> failure.key().offset()))
                        .orElse(null);
        if (current == null) {
            return Health.up().withDetail("enabled", true).build();
        }
        return Health.down()
                .withDetail("enabled", true)
                .withDetail("failedRecords", failures.size())
                .withDetail("topic", current.key().topic())
                .withDetail("partition", current.key().partition())
                .withDetail("offset", current.key().offset())
                .withDetail("error", current.error())
                .build();
    }

    private record RecordKey(String topic, int partition, long offset) {

        private static RecordKey from(ConsumerRecord<byte[], byte[]> record) {
            return new RecordKey(record.topic(), record.partition(), record.offset());
        }
    }

    private record Failure(RecordKey key, String error) {}
}
