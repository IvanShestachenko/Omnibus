package cz.cvut.ear.bus2holiday.payment.refund;

import cz.cvut.ear.bus2holiday.payment.domain.PaymentStatus;
import cz.cvut.ear.bus2holiday.payment.gateway.GatewayRefundResult;
import cz.cvut.ear.bus2holiday.payment.gateway.PaymentGateway;
import cz.cvut.ear.bus2holiday.payment.gateway.PaymentGatewayException;

import org.springframework.stereotype.Service;

@Service
public class PaymentRefundApplicationService {

    private final PaymentRefundTransactionService transactions;
    private final PaymentGateway paymentGateway;

    public PaymentRefundApplicationService(
            PaymentRefundTransactionService transactions,
            PaymentGateway paymentGateway) {
        this.transactions = transactions;
        this.paymentGateway = paymentGateway;
    }

    public Result refund(PaymentRefundCommand command) {
        RefundablePayment payment = transactions.load(command.paymentId());
        validateFacts(payment, command);

        if (payment.status() == PaymentStatus.REFUNDED) {
            return new Result(payment.refundTransactionId(), true);
        }
        if (payment.status() != PaymentStatus.COMPLETED) {
            throw new PaymentRefundException(
                    "Only completed payments can be refunded; current status is " + payment.status());
        }

        GatewayRefundResult gatewayResult;
        try {
            gatewayResult =
                    paymentGateway.refund(
                            command.paymentId(),
                            command.externalTransactionId(),
                            command.amount(),
                            command.currency());
        } catch (PaymentGatewayException exception) {
            throw new PaymentRefundException("Payment gateway refund failed", exception);
        }
        String externalRefundId = validRefundId(gatewayResult);
        boolean changed = transactions.recordRefund(command, externalRefundId);
        return new Result(externalRefundId, !changed);
    }

    private void validateFacts(RefundablePayment payment, PaymentRefundCommand command) {
        if (!payment.paymentId().equals(command.paymentId())
                || !payment.reservationId().equals(command.reservationId())
                || !payment.userId().equals(command.userId())
                || payment.amount().compareTo(command.amount()) != 0
                || !payment.currency().equals(command.currency())
                || !command.externalTransactionId().equals(payment.externalTransactionId())
                || payment.paidAt() == null
                || !payment.paidAt().isEqual(command.paidAt())) {
            throw new PaymentRefundException("Refund command does not match immutable payment facts");
        }
    }

    private String validRefundId(GatewayRefundResult result) {
        if (result == null
                || result.externalRefundId() == null
                || result.externalRefundId().isBlank()
                || result.externalRefundId().length() > 100) {
            throw new PaymentRefundException("Payment gateway returned an invalid refund result");
        }
        return result.externalRefundId();
    }

    public record Result(String externalRefundId, boolean replayed) {}
}
