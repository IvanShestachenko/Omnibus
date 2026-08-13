package cz.cvut.ear.bus2holiday.payment.refund;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicReference;

@Component("paymentRefundCommands")
public class PaymentRefundCommandsHealthIndicator implements HealthIndicator {

    private final boolean enabled;
    private final AtomicReference<Failure> failure = new AtomicReference<>();

    public PaymentRefundCommandsHealthIndicator(
            @Value("${payment.refunds.commands.enabled:false}") boolean enabled) {
        this.enabled = enabled;
    }

    public void processingSucceeded() {
        failure.set(null);
    }

    public void processingFailed(
            ConsumerRecord<byte[], byte[]> record, Exception exception) {
        failure.set(
                new Failure(
                        record.topic(),
                        record.partition(),
                        record.offset(),
                        exception.getClass().getSimpleName()));
    }

    @Override
    public Health health() {
        if (!enabled) {
            return Health.up().withDetail("enabled", false).build();
        }

        Failure current = failure.get();
        if (current == null) {
            return Health.up().withDetail("enabled", true).build();
        }
        return Health.down()
                .withDetail("enabled", true)
                .withDetail("topic", current.topic())
                .withDetail("partition", current.partition())
                .withDetail("offset", current.offset())
                .withDetail("error", current.error())
                .build();
    }

    private record Failure(String topic, int partition, long offset, String error) {}
}
