package cz.cvut.ear.bus2holiday.payment.reservation;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Component
@ConditionalOnProperty(
        prefix = "payment.reservations",
        name = "enabled",
        havingValue = "true")
public class ReservationClosureRetryPublisher {

    private final KafkaTemplate<byte[], byte[]> kafkaTemplate;
    private final String retryTopic;

    public ReservationClosureRetryPublisher(
            KafkaTemplate<byte[], byte[]> kafkaTemplate,
            @Value("${payment.reservations.retry-topic}") String retryTopic) {
        this.kafkaTemplate = kafkaTemplate;
        this.retryTopic = retryTopic;
    }

    public void publish(ConsumerRecord<byte[], byte[]> source) {
        try {
            kafkaTemplate
                    .send(retryTopic, source.key(), source.value())
                    .get(10L, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ReservationClosurePaymentException(
                    "Reservation closure retry publication was interrupted",
                    exception);
        } catch (ExecutionException | TimeoutException exception) {
            throw new ReservationClosurePaymentException(
                    "Reservation closure retry could not be published",
                    exception);
        }
    }
}
