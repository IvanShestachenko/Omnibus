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
public class ReservationClosureConsumer {

    private static final Logger LOG = LoggerFactory.getLogger(ReservationClosureConsumer.class);
    private static final Duration INITIATION_RACE_GRACE = Duration.ofSeconds(30);

    private final ReservationClosureEventParser parser;
    private final ReservationClosurePaymentReconciliationService applicationService;
    private final ReservationClosureHealthIndicator healthIndicator;
    private final ReservationClosureRetryPublisher retryPublisher;

    public ReservationClosureConsumer(
            ReservationClosureEventParser parser,
            ReservationClosurePaymentReconciliationService applicationService,
            ReservationClosureHealthIndicator healthIndicator,
            ReservationClosureRetryPublisher retryPublisher) {
        this.parser = parser;
        this.applicationService = applicationService;
        this.healthIndicator = healthIndicator;
        this.retryPublisher = retryPublisher;
    }

    @KafkaListener(
            topics = "${payment.reservations.topic}",
            groupId = "${payment.reservations.consumer-group-id}",
            containerFactory = "reservationClosureKafkaListenerContainerFactory")
    public void onReservationChange(ConsumerRecord<byte[], byte[]> record) throws IOException {
        process(record, true);
    }

    @KafkaListener(
            topics = "${payment.reservations.retry-topic}",
            groupId = "${payment.reservations.consumer-group-id}-retry",
            containerFactory = "reservationClosureKafkaListenerContainerFactory")
    public void onReservationRetry(ConsumerRecord<byte[], byte[]> record) throws IOException {
        process(record, false);
    }

    private void process(ConsumerRecord<byte[], byte[]> record, boolean initial)
            throws IOException {
        try {
            Optional<ReservationClosureEvent> parsed = parser.parse(record.value());
            if (parsed.isPresent()) {
                ReservationClosureEvent event = parsed.orElseThrow();
                if (!initial) {
                    awaitInitiationRace(event);
                }
                ReservationClosurePaymentReconciliationService.Result result = reconcile(event);
                if (initial && result.requiresDelayedRetry()) {
                    retryPublisher.publish(record);
                }
                if (!initial && result.requiresManualReconciliation()) {
                    throw new ReservationClosurePaymentException(
                            "Payment provider session is still not attached after the "
                                    + "initiation race window");
                }
            }
            healthIndicator.processingSucceeded(record);
        } catch (IOException | RuntimeException exception) {
            healthIndicator.processingFailed(record, exception);
            throw exception;
        }
    }

    private ReservationClosurePaymentReconciliationService.Result reconcile(
            ReservationClosureEvent event) {
        ReservationClosurePaymentReconciliationService.Result result =
                applicationService.reconcile(event.reservationId(), event.status());
        LOG.atInfo()
                .addKeyValue("event.action", "reservation_closure_payment_reconciled")
                .addKeyValue("reservation.id", event.reservationId())
                .addKeyValue("reservation.status", event.status())
                .addKeyValue("result", result)
                .log("Reconciled payment after reservation closure");
        return result;
    }

    private void awaitInitiationRace(ReservationClosureEvent event) {
        OffsetDateTime retryAt = event.closedAt().plus(INITIATION_RACE_GRACE);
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
            throw new ReservationClosurePaymentException(
                    "Reservation closure retry was interrupted",
                    exception);
        }
    }
}
