package cz.cvut.ear.bus2holiday.payment.reservation;

import cz.cvut.ear.bus2holiday.payment.application.PaymentSnapshot;
import cz.cvut.ear.bus2holiday.payment.application.PaymentTransactionService;
import cz.cvut.ear.bus2holiday.payment.core.ReservationStatus;
import cz.cvut.ear.bus2holiday.payment.domain.PaymentStatus;
import cz.cvut.ear.bus2holiday.payment.gateway.GatewayPaymentResult;
import cz.cvut.ear.bus2holiday.payment.gateway.GatewayPaymentState;
import cz.cvut.ear.bus2holiday.payment.gateway.PaymentGateway;
import cz.cvut.ear.bus2holiday.payment.gateway.PaymentGatewayException;

import org.springframework.stereotype.Service;

@Service
public class ReservationClosurePaymentReconciliationService {

    private final PaymentTransactionService transactions;
    private final PaymentGateway paymentGateway;

    public ReservationClosurePaymentReconciliationService(
            PaymentTransactionService transactions,
            PaymentGateway paymentGateway) {
        this.transactions = transactions;
        this.paymentGateway = paymentGateway;
    }

    public Result reconcile(Long reservationId, ReservationStatus closureStatus) {
        validateClosureStatus(closureStatus);

        PaymentSnapshot payment =
                transactions.findActiveByReservationId(reservationId).orElse(null);
        if (payment == null) {
            return Result.NO_ACTIVE_PAYMENT;
        }
        if (payment.status() == PaymentStatus.COMPLETED) {
            // Core owns the refund decision. Its Payment.COMPLETED CDC handler observes the
            // closed reservation and writes the durable refund command in the Core transaction.
            return Result.COMPLETED_AWAITING_CORE;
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
            throw new ReservationClosurePaymentException(
                    "Payment provider reconciliation failed", exception);
        }
        if (providerResult == null || providerResult.state() == null) {
            throw new ReservationClosurePaymentException(
                    "Payment provider returned an invalid reconciliation result");
        }

        if (providerResult.state() == GatewayPaymentState.REQUIRES_ACTION) {
            try {
                paymentGateway.cancel(
                        payment.paymentToken(), payment.externalTransactionId());
            } catch (PaymentGatewayException exception) {
                throw new ReservationClosurePaymentException(
                        "Payment provider cancellation failed", exception);
            }
            return cancelPending(payment, closureStatus);
        }
        if (providerResult.state() == GatewayPaymentState.CANCELLED) {
            // This closes the crash gap after a successful provider cancellation but before the
            // local transaction committed. A retry can observe provider truth and converge.
            return cancelPending(payment, closureStatus);
        }

        return map(
                transactions
                        .applyGatewayResult(
                                payment.paymentToken(),
                                payment.userId(),
                                providerResult.state())
                        .status());
    }

    private Result cancelPending(
            PaymentSnapshot payment,
            ReservationStatus closureStatus) {
        return map(
                transactions
                        .cancelPending(
                                payment.paymentToken(),
                                payment.userId(),
                                cancellationReason(closureStatus))
                        .status());
    }

    private String cancellationReason(ReservationStatus closureStatus) {
        return switch (closureStatus) {
            case TIMED_OUT -> "Reservation payment window elapsed";
            case CANCELLED -> "Reservation was cancelled";
            default -> throw new IllegalArgumentException(
                    "Reservation status does not close payment processing: " + closureStatus);
        };
    }

    private void validateClosureStatus(ReservationStatus closureStatus) {
        if (closureStatus != ReservationStatus.TIMED_OUT
                && closureStatus != ReservationStatus.CANCELLED) {
            throw new IllegalArgumentException(
                    "Reservation status does not close payment processing: " + closureStatus);
        }
    }

    private Result map(PaymentStatus status) {
        return switch (status) {
            case COMPLETED -> Result.COMPLETED_AWAITING_CORE;
            case CANCELLED -> Result.CANCELLED;
            case FAILED -> Result.FAILED;
            case REFUNDED -> Result.REFUNDED;
            case PENDING -> throw new ReservationClosurePaymentException(
                    "Payment remained pending after reservation closure reconciliation");
        };
    }

    public enum Result {
        NO_ACTIVE_PAYMENT,
        SESSION_NOT_ATTACHED,
        CANCELLED,
        FAILED,
        COMPLETED_AWAITING_CORE,
        REFUNDED;

        public boolean requiresDelayedRetry() {
            return this == NO_ACTIVE_PAYMENT || this == SESSION_NOT_ATTACHED;
        }

        public boolean requiresManualReconciliation() {
            return this == SESSION_NOT_ATTACHED;
        }
    }
}
