package cz.cvut.ear.bus2holiday.messaging.payment;

import cz.cvut.ear.bus2holiday.service.ReservationPaymentCompletionService;
import cz.cvut.ear.bus2holiday.service.ReservationPaymentCompletionService.Result;
import cz.cvut.ear.bus2holiday.model.enums.PaymentCompletionOutcome;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.io.IOException;

@Component
@ConditionalOnProperty(prefix = "app.payments.cdc", name = "enabled", havingValue = "true")
public class PaymentCompletionConsumer {

    private static final Logger LOG = LoggerFactory.getLogger(PaymentCompletionConsumer.class);

    private final PaymentCompletedEventParser parser;
    private final ReservationPaymentCompletionService completionService;
    private final PaymentCdcHealthIndicator healthIndicator;

    public PaymentCompletionConsumer(
            PaymentCompletedEventParser parser,
            ReservationPaymentCompletionService completionService,
            PaymentCdcHealthIndicator healthIndicator) {
        this.parser = parser;
        this.completionService = completionService;
        this.healthIndicator = healthIndicator;
    }

    @KafkaListener(
            topics = "${app.payments.cdc.topic}",
            groupId = "${app.payments.cdc.consumer-group-id}",
            containerFactory = "paymentKafkaListenerContainerFactory")
    public void onPaymentChange(ConsumerRecord<byte[], byte[]> record) throws IOException {
        try {
            parser.parse(record.value())
                    .ifPresent(
                            payment -> logAfterCommit(payment, completionService.apply(payment)));
            healthIndicator.processingSucceeded();
        } catch (IOException | RuntimeException exception) {
            healthIndicator.processingFailed(record, exception);
            throw exception;
        }
    }

    private void logAfterCommit(PaymentCompletedEvent payment, Result result) {
        if (result.replayed()
                && result.outcome() == PaymentCompletionOutcome.CONFIRMED) {
            LOG.atDebug()
                    .addKeyValue("event.action", "payment_completion_replayed")
                    .addKeyValue("payment.id", payment.paymentId())
                    .addKeyValue("reservation.id", payment.reservationId())
                    .addKeyValue("payment.outcome", result.outcome())
                    .addKeyValue("reason", result.reason())
                    .log("Completed payment was already recorded by Core");
            return;
        }

        switch (result.outcome()) {
            case CONFIRMED ->
                    LOG.atInfo()
                            .addKeyValue("event.action", "payment_reservation_confirmed")
                            .addKeyValue("payment.id", payment.paymentId())
                            .addKeyValue("reservation.id", payment.reservationId())
                            .log("Confirmed reservation from completed payment CDC event");
            case REFUND_REQUIRED ->
                    LOG.atWarn()
                            .addKeyValue("event.action", "payment_refund_required")
                            .addKeyValue("payment.id", payment.paymentId())
                            .addKeyValue("reservation.id", payment.reservationId())
                            .addKeyValue("reason", result.reason())
                            .addKeyValue("payment.replayed", result.replayed())
                            .addKeyValue("reservation.status", result.reservationStatus())
                            .addKeyValue("trip.status", result.tripStatus())
                            .log(
                                    "Completed payment cannot be applied automatically; refund follow-up required");
        }
    }
}
