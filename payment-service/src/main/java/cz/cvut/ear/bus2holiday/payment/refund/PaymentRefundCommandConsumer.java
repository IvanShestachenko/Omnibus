package cz.cvut.ear.bus2holiday.payment.refund;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.io.IOException;

@Component
@ConditionalOnProperty(
        prefix = "payment.refunds.commands",
        name = "enabled",
        havingValue = "true")
public class PaymentRefundCommandConsumer {

    private static final Logger LOG = LoggerFactory.getLogger(PaymentRefundCommandConsumer.class);

    private final PaymentRefundCommandParser parser;
    private final PaymentRefundApplicationService refundService;
    private final PaymentRefundCommandsHealthIndicator healthIndicator;

    public PaymentRefundCommandConsumer(
            PaymentRefundCommandParser parser,
            PaymentRefundApplicationService refundService,
            PaymentRefundCommandsHealthIndicator healthIndicator) {
        this.parser = parser;
        this.refundService = refundService;
        this.healthIndicator = healthIndicator;
    }

    @KafkaListener(
            topics = "${payment.refunds.commands.topic}",
            groupId = "${payment.refunds.commands.consumer-group-id}",
            containerFactory = "paymentRefundKafkaListenerContainerFactory")
    public void onRefundCommand(ConsumerRecord<byte[], byte[]> record) throws IOException {
        try {
            parser.parse(record.value())
                    .ifPresent(command -> logResult(command, refundService.refund(command)));
            healthIndicator.processingSucceeded();
        } catch (IOException | RuntimeException exception) {
            healthIndicator.processingFailed(record, exception);
            throw exception;
        }
    }

    private void logResult(
            PaymentRefundCommand command,
            PaymentRefundApplicationService.Result result) {
        if (result.replayed()) {
            LOG.atDebug()
                    .addKeyValue("event.action", "payment_refund_replayed")
                    .addKeyValue("payment.id", command.paymentId())
                    .addKeyValue("reservation.id", command.reservationId())
                    .addKeyValue("refund.id", result.externalRefundId())
                    .log("Payment refund command was already applied");
            return;
        }

        LOG.atInfo()
                .addKeyValue("event.action", "payment_refunded")
                .addKeyValue("payment.id", command.paymentId())
                .addKeyValue("reservation.id", command.reservationId())
                .addKeyValue("refund.id", result.externalRefundId())
                .addKeyValue("reason", command.reason())
                .log("Payment refund command applied");
    }
}
