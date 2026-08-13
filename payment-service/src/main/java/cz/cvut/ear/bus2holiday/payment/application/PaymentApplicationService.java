package cz.cvut.ear.bus2holiday.payment.application;

import cz.cvut.ear.bus2holiday.payment.core.BookingEligibilityClient;
import cz.cvut.ear.bus2holiday.payment.core.CoreClientException;
import cz.cvut.ear.bus2holiday.payment.core.PaymentEligibility;
import cz.cvut.ear.bus2holiday.payment.core.ReservationStatus;
import cz.cvut.ear.bus2holiday.payment.core.TripStatus;
import cz.cvut.ear.bus2holiday.payment.domain.Payment;
import cz.cvut.ear.bus2holiday.payment.domain.PaymentStatus;
import cz.cvut.ear.bus2holiday.payment.gateway.GatewayPaymentResult;
import cz.cvut.ear.bus2holiday.payment.gateway.GatewayPaymentSession;
import cz.cvut.ear.bus2holiday.payment.gateway.GatewayPaymentState;
import cz.cvut.ear.bus2holiday.payment.gateway.PaymentGateway;
import cz.cvut.ear.bus2holiday.payment.gateway.PaymentGatewayException;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

@Service
public class PaymentApplicationService {

    private static final Set<TripStatus> PAYABLE_TRIP_STATUSES =
            EnumSet.of(TripStatus.SCHEDULED, TripStatus.IN_PROGRESS);

    private final BookingEligibilityClient eligibilityClient;
    private final PaymentTransactionService transactions;
    private final PaymentGateway paymentGateway;

    public PaymentApplicationService(
            BookingEligibilityClient eligibilityClient,
            PaymentTransactionService transactions,
            PaymentGateway paymentGateway) {
        this.eligibilityClient = eligibilityClient;
        this.transactions = transactions;
        this.paymentGateway = paymentGateway;
    }

    public InitiatedPayment initiate(
            Long userId,
            Long reservationId,
            String paymentMethodId) {
        PaymentEligibility eligibility;
        try {
            eligibility = fetchEligibility(reservationId);
        } catch (CoreClientException exception) {
            throw mapCoreFailure(exception);
        }
        validateEligibility(eligibility, reservationId, userId);

        InitiatedPayment initiated;
        try {
            initiated =
                    transactions.createOrReuse(
                            reservationId,
                            userId,
                            eligibility.amount(),
                            paymentMethodId);
        } catch (DataIntegrityViolationException ignored) {
            initiated =
                    transactions
                            .findReusableActive(reservationId, userId, paymentMethodId)
                            .orElse(null);
            if (initiated == null) {
                initiated =
                        transactions.createOrReuse(
                                reservationId,
                                userId,
                                eligibility.amount(),
                                paymentMethodId);
            }
        }

        PaymentSnapshot payment = ensureGatewaySession(initiated.payment());
        return new InitiatedPayment(payment, initiated.created());
    }

    public PaymentSnapshot confirm(Long userId, UUID paymentToken) {
        PaymentSnapshot payment =
                transactions
                        .findOwned(paymentToken, userId)
                        .orElseThrow(
                                () -> new PaymentOperationException(
                                        PaymentOperationException.Reason.PAYMENT_NOT_FOUND));

        if (payment.status() == PaymentStatus.COMPLETED) {
            return payment;
        }
        if (payment.status() == PaymentStatus.FAILED) {
            throw new PaymentOperationException(
                    PaymentOperationException.Reason.PAYMENT_DECLINED);
        }
        if (payment.status() != PaymentStatus.PENDING) {
            throw new PaymentOperationException(
                    PaymentOperationException.Reason.PAYMENT_STATE_CONFLICT);
        }

        try {
            PaymentEligibility eligibility = fetchEligibility(payment.reservationId());
            validateEligibility(
                    eligibility,
                    payment.reservationId(),
                    userId);
            validateSnapshot(payment, eligibility);
        } catch (CoreClientException exception) {
            return handleCoreFailureDuringConfirmation(payment, exception);
        }
        payment = ensureGatewaySession(payment);

        GatewayPaymentResult gatewayResult;
        try {
            gatewayResult = paymentGateway.retrieve(payment.externalTransactionId());
        } catch (PaymentGatewayException exception) {
            throw mapGatewayFailure(exception);
        }
        if (gatewayResult == null || gatewayResult.state() == null) {
            throw new PaymentOperationException(
                    PaymentOperationException.Reason.GATEWAY_BAD_RESPONSE);
        }

        PaymentSnapshot result =
                transactions.applyGatewayResult(
                        payment.paymentToken(),
                        userId,
                        gatewayResult.state());
        if (result.status() == PaymentStatus.COMPLETED) {
            return result;
        }
        if (result.status() == PaymentStatus.FAILED) {
            throw new PaymentOperationException(
                    PaymentOperationException.Reason.PAYMENT_DECLINED);
        }
        throw new PaymentOperationException(
                PaymentOperationException.Reason.PAYMENT_STATE_CONFLICT);
    }

    private PaymentSnapshot ensureGatewaySession(PaymentSnapshot payment) {
        if (payment.status() != PaymentStatus.PENDING
                || payment.externalTransactionId() != null) {
            return payment;
        }

        GatewayPaymentSession session;
        try {
            session =
                    paymentGateway.openSession(
                            payment.paymentToken(),
                            payment.amount(),
                            payment.currency(),
                            payment.paymentMethodId());
        } catch (PaymentGatewayException exception) {
            if (exception.reason() == PaymentGatewayException.Reason.INVALID_PAYMENT_METHOD) {
                transactions.failPending(
                        payment.paymentToken(),
                        payment.userId(),
                        "Unsupported payment method");
            }
            throw mapGatewayFailure(exception);
        }

        if (session == null
                || session.state() != GatewayPaymentState.REQUIRES_ACTION
                || session.externalTransactionId() == null
                || session.externalTransactionId().isBlank()
                || session.externalTransactionId().length() > 100) {
            throw new PaymentOperationException(
                    PaymentOperationException.Reason.GATEWAY_BAD_RESPONSE);
        }
        return transactions.attachGatewaySession(
                payment.paymentToken(),
                payment.userId(),
                session.externalTransactionId());
    }

    private PaymentEligibility fetchEligibility(Long reservationId) {
        return eligibilityClient.getEligibility(reservationId);
    }

    private void validateEligibility(
            PaymentEligibility eligibility,
            Long requestedReservationId,
            Long authenticatedUserId) {
        if (eligibility == null
                || !requestedReservationId.equals(eligibility.id())
                || eligibility.userId() == null
                || eligibility.userId() <= 0
                || !isValidMoney(eligibility.amount())
                || !Payment.BASE_CURRENCY.equals(eligibility.currency())
                || eligibility.status() != ReservationStatus.PENDING
                || !PAYABLE_TRIP_STATUSES.contains(eligibility.tripStatus())) {
            throw new PaymentOperationException(
                    PaymentOperationException.Reason.CORE_BAD_RESPONSE);
        }
        if (!authenticatedUserId.equals(eligibility.userId())) {
            throw new PaymentOperationException(
                    PaymentOperationException.Reason.OWNERSHIP_MISMATCH);
        }
    }

    private void validateSnapshot(
            PaymentSnapshot payment,
            PaymentEligibility eligibility) {
        if (!payment.reservationId().equals(eligibility.id())
                || !payment.userId().equals(eligibility.userId())
                || payment.amount().compareTo(eligibility.amount()) != 0
                || !payment.currency().equals(eligibility.currency())) {
            throw new PaymentOperationException(
                    PaymentOperationException.Reason.CORE_BAD_RESPONSE);
        }
    }

    private boolean isValidMoney(BigDecimal value) {
        return value != null
                && value.signum() > 0
                && value.scale() <= 2
                && value.precision() - value.scale() <= 8;
    }

    private PaymentSnapshot handleCoreFailureDuringConfirmation(
            PaymentSnapshot payment,
            CoreClientException exception) {
        if (isDefinitiveEligibilityFailure(exception.reason())) {
            PaymentSnapshot afterCancellation =
                    transactions.cancelPending(
                            payment.paymentToken(),
                            payment.userId(),
                            "Reservation is no longer payable");
            if (afterCancellation.status() == PaymentStatus.COMPLETED) {
                return afterCancellation;
            }
        }
        throw mapCoreFailure(exception);
    }

    private boolean isDefinitiveEligibilityFailure(CoreClientException.Reason reason) {
        return switch (reason) {
            case NOT_FOUND, FORBIDDEN, EXPIRED, NOT_PAYABLE -> true;
            case BAD_RESPONSE, UNAVAILABLE, TIMEOUT -> false;
        };
    }

    private PaymentOperationException mapCoreFailure(CoreClientException exception) {
        PaymentOperationException.Reason reason =
                switch (exception.reason()) {
                    case NOT_FOUND -> PaymentOperationException.Reason.CORE_NOT_FOUND;
                    case FORBIDDEN -> PaymentOperationException.Reason.CORE_FORBIDDEN;
                    case EXPIRED -> PaymentOperationException.Reason.CORE_EXPIRED;
                    case NOT_PAYABLE -> PaymentOperationException.Reason.CORE_NOT_PAYABLE;
                    case BAD_RESPONSE -> PaymentOperationException.Reason.CORE_BAD_RESPONSE;
                    case UNAVAILABLE -> PaymentOperationException.Reason.CORE_UNAVAILABLE;
                    case TIMEOUT -> PaymentOperationException.Reason.CORE_TIMEOUT;
                };
        return new PaymentOperationException(reason);
    }

    private PaymentOperationException mapGatewayFailure(PaymentGatewayException exception) {
        PaymentOperationException.Reason reason =
                switch (exception.reason()) {
                    case INVALID_PAYMENT_METHOD ->
                            PaymentOperationException.Reason.INVALID_PAYMENT_METHOD;
                    case INVALID_SESSION ->
                            PaymentOperationException.Reason.GATEWAY_BAD_RESPONSE;
                    case UNAVAILABLE ->
                            PaymentOperationException.Reason.GATEWAY_UNAVAILABLE;
                };
        return new PaymentOperationException(reason);
    }
}
