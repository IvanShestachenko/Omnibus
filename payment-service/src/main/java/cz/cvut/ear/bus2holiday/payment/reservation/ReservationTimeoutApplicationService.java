package cz.cvut.ear.bus2holiday.payment.reservation;

import cz.cvut.ear.bus2holiday.payment.application.PaymentSnapshot;
import cz.cvut.ear.bus2holiday.payment.application.PaymentTransactionService;
import cz.cvut.ear.bus2holiday.payment.domain.PaymentStatus;
import cz.cvut.ear.bus2holiday.payment.gateway.GatewayPaymentResult;
import cz.cvut.ear.bus2holiday.payment.gateway.GatewayPaymentState;
import cz.cvut.ear.bus2holiday.payment.gateway.PaymentGateway;
import cz.cvut.ear.bus2holiday.payment.gateway.PaymentGatewayException;

import org.springframework.stereotype.Service;

@Service
public class ReservationTimeoutApplicationService {

    private final PaymentTransactionService transactions;
    private final PaymentGateway paymentGateway;

    public ReservationTimeoutApplicationService(
            PaymentTransactionService transactions,
            PaymentGateway paymentGateway) {
        this.transactions = transactions;
        this.paymentGateway = paymentGateway;
    }

    public Result reconcile(Long reservationId) {
        PaymentSnapshot payment =
                transactions.findLatestByReservationId(reservationId).orElse(null);
        if (payment == null) {
            return Result.NO_PAYMENT;
        }
        if (payment.status() == PaymentStatus.COMPLETED) {
            // Core owns the refund decision. Its existing Payment.COMPLETED CDC handler observes
            // TIMED_OUT and writes the durable refund command in the Core transaction.
            return Result.COMPLETED_AWAITING_CORE;
        }
        if (payment.status() != PaymentStatus.PENDING) {
            return map(payment.status());
        }
        if (payment.externalTransactionId() == null) {
            // openSession may be running outside the database transaction. Cancelling this row
            // would make a later provider ID impossible to attach and could hide a successful
            // charge. The delayed retry lane checks again after the initiation race window.
            return Result.SESSION_NOT_ATTACHED;
        }

        GatewayPaymentResult providerResult;
        try {
            providerResult = paymentGateway.retrieve(payment.externalTransactionId());
        } catch (PaymentGatewayException exception) {
            if (exception.reason() == PaymentGatewayException.Reason.INVALID_SESSION) {
                return map(
                        transactions
                                .failPending(
                                        payment.paymentToken(),
                                        payment.userId(),
                                        "Payment provider session was not found")
                                .status());
            }
            throw new ReservationTimeoutPaymentException(
                    "Payment provider reconciliation failed", exception);
        }
        if (providerResult == null || providerResult.state() == null) {
            throw new ReservationTimeoutPaymentException(
                    "Payment provider returned an invalid reconciliation result");
        }

        if (providerResult.state() == GatewayPaymentState.REQUIRES_ACTION) {
            try {
                paymentGateway.cancel(
                        payment.paymentToken(), payment.externalTransactionId());
            } catch (PaymentGatewayException exception) {
                throw new ReservationTimeoutPaymentException(
                        "Payment provider cancellation failed", exception);
            }
            return map(
                    transactions
                            .cancelPending(
                                    payment.paymentToken(),
                                    payment.userId(),
                                    "Reservation payment window elapsed")
                            .status());
        }

        return map(
                transactions
                        .applyGatewayResult(
                                payment.paymentToken(),
                                payment.userId(),
                                providerResult.state())
                        .status());
    }

    private Result map(PaymentStatus status) {
        return switch (status) {
            case COMPLETED -> Result.COMPLETED_AWAITING_CORE;
            case CANCELLED -> Result.CANCELLED;
            case FAILED -> Result.FAILED;
            case REFUNDED -> Result.REFUNDED;
            case PENDING -> throw new ReservationTimeoutPaymentException(
                    "Payment remained pending after timeout reconciliation");
        };
    }

    public enum Result {
        NO_PAYMENT,
        SESSION_NOT_ATTACHED,
        CANCELLED,
        FAILED,
        COMPLETED_AWAITING_CORE,
        REFUNDED;

        public boolean requiresDelayedRetry() {
            return this == NO_PAYMENT || this == SESSION_NOT_ATTACHED;
        }
    }
}
