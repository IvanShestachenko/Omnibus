package cz.cvut.ear.bus2holiday.payment.reservation;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

@Component
@ConditionalOnProperty(
        prefix = "payment.reservations",
        name = "enabled",
        havingValue = "true")
public class ReservationTimeoutConsumer {

    private static final Logger LOG = LoggerFactory.getLogger(ReservationTimeoutConsumer.class);
    private static final Duration INITIATION_RACE_GRACE = Duration.ofSeconds(30);

    private final ReservationTimedOutEventParser parser;
    private final ReservationTimeoutApplicationService applicationService;
    private final ReservationTimeoutHealthIndicator healthIndicator;
    private final ReservationTimeoutRetryPublisher retryPublisher;

    public ReservationTimeoutConsumer(
            ReservationTimedOutEventParser parser,
            ReservationTimeoutApplicationService applicationService,
            ReservationTimeoutHealthIndicator healthIndicator,
            ReservationTimeoutRetryPublisher retryPublisher) {
        this.parser = parser;
        this.applicationService = applicationService;
        this.healthIndicator = healthIndicator;
        this.retryPublisher = retryPublisher;
    }

    @KafkaListener(
            topics = "${payment.reservations.topic}",
            groupId = "${payment.reservations.consumer-group-id}",
            containerFactory = "reservationTimeoutKafkaListenerContainerFactory")
    public void onReservationChange(ConsumerRecord<byte[], byte[]> record) throws IOException {
        process(record, true);
    }

    @KafkaListener(
            topics = "${payment.reservations.retry-topic}",
            groupId = "${payment.reservations.consumer-group-id}-retry",
            containerFactory = "reservationTimeoutKafkaListenerContainerFactory")
    public void onReservationRetry(ConsumerRecord<byte[], byte[]> record) throws IOException {
        process(record, false);
    }

    private void process(ConsumerRecord<byte[], byte[]> record, boolean initial)
            throws IOException {
        try {
            Optional<ReservationTimedOutEvent> parsed = parser.parse(record.value());
            if (parsed.isPresent()) {
                ReservationTimedOutEvent event = parsed.orElseThrow();
                if (!initial) {
                    awaitInitiationRace(event);
                }
                ReservationTimeoutApplicationService.Result result = reconcile(event);
                if (initial && result.requiresDelayedRetry()) {
                    retryPublisher.publish(record);
                }
            }
            healthIndicator.processingSucceeded(record);
        } catch (IOException | RuntimeException exception) {
            healthIndicator.processingFailed(record, exception);
            throw exception;
        }
    }

    private ReservationTimeoutApplicationService.Result reconcile(
            ReservationTimedOutEvent event) {
        ReservationTimeoutApplicationService.Result result =
                applicationService.reconcile(event.reservationId());
        LOG.atInfo()
                .addKeyValue("event.action", "reservation_timeout_payment_reconciled")
                .addKeyValue("reservation.id", event.reservationId())
                .addKeyValue("result", result)
                .log("Reconciled payment after reservation timeout");
        return result;
    }

    private void awaitInitiationRace(ReservationTimedOutEvent event) {
        OffsetDateTime retryAt = event.timedOutAt().plus(INITIATION_RACE_GRACE);
        long remainingMillis =
                Duration.between(OffsetDateTime.now(ZoneOffset.UTC), retryAt).toMillis();
        long boundedDelay =
                Math.min(
                        INITIATION_RACE_GRACE.toMillis(),
                        Math.max(0L, remainingMillis));
        if (boundedDelay == 0L) {
            return;
        }
        try {
            Thread.sleep(boundedDelay);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ReservationTimeoutPaymentException(
                    "Reservation timeout retry was interrupted",
                    exception);
        }
    }
}
