package cz.cvut.ear.bus2holiday.payment.application;

import cz.cvut.ear.bus2holiday.payment.core.BookingEligibilityClient;
import cz.cvut.ear.bus2holiday.payment.core.CoreClientException;
import cz.cvut.ear.bus2holiday.payment.core.PaymentEligibility;
import cz.cvut.ear.bus2holiday.payment.core.ReservationStatus;
import cz.cvut.ear.bus2holiday.payment.core.TripStatus;
import cz.cvut.ear.bus2holiday.payment.domain.Payment;
import cz.cvut.ear.bus2holiday.payment.domain.PaymentStatus;
import cz.cvut.ear.bus2holiday.payment.gateway.GatewayClientConfiguration;
import cz.cvut.ear.bus2holiday.payment.gateway.GatewayPaymentResult;
import cz.cvut.ear.bus2holiday.payment.gateway.GatewayPaymentSession;
import cz.cvut.ear.bus2holiday.payment.gateway.GatewayPaymentState;
import cz.cvut.ear.bus2holiday.payment.gateway.PaymentGateway;
import cz.cvut.ear.bus2holiday.payment.gateway.PaymentGatewayException;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
/**
 * Entry point for paying a reservation.
 *
 * <p>Paying touches three collaborators that must be used in a fixed order: booking eligibility is
 * checked over HTTP against Core, a payment row is persisted, and only then is the provider
 * charged. The order is not incidental — reversing any two of them either charges for a reservation
 * that cannot be paid, or takes money with no local record of it. Keeping the sequence and its
 * failure handling in one class is what stops that order from being re-derived at each call site.
 *
 * <p>Payment is deliberately two-phase. {@link #initiate} reserves a payment and returns a token;
 * {@link #confirm} settles it. A single call would leave the client unable to distinguish "not
 * charged" from "charged but the response was lost", which is exactly the case that must not be
 * retried blindly.
 *
 * <p>Once the provider holds a session, its outcome is treated as the financial fact. This service
 * does not confirm the reservation itself: it records the payment, and Core reacts to that row
 * through change-data capture. That keeps the money decision and the booking decision in the
 * service that owns each, at the cost of the confirmation being eventually consistent.
 *
 * <p>Patterns: <b>Facade</b> over the eligibility client, the transaction service, and the payment
 * gateway — the controller depends on this one type instead of the three. The gateway itself is a
 * <b>Strategy</b> ({@link cz.cvut.ear.bus2holiday.payment.gateway.PaymentGateway}), so the provider
 * can be swapped without touching this class. With no provider configured, {@link #initiate} refuses
 * before anything is persisted, so an unconfigured deployment never holds a payment it cannot
 * settle.
 */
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

    /** Browser-safe provider settings, or empty when this deployment has no payment provider. */
    public Optional<GatewayClientConfiguration> clientConfiguration() {
        return paymentGateway.clientConfiguration();
    }

    /**
     * Starts payment for a reservation and returns the token used to confirm it.
     *
     * <p>Eligibility is asked of Core rather than judged locally: this service holds no booking
     * state, so whether a reservation is still payable — not cancelled, not expired, owned by this
     * user, on a trip that has not departed — is only knowable there.
     *
     * <p>Reuses an existing payment instead of creating a second one when called again for the same
     * reservation, so a client retry after a lost response resumes the original attempt.
     *
     * @return the payment, whether it was newly created (which the controller turns into 201 or
     *     200), and the client secret the browser confirms the provider session with
     * @throws PaymentOperationException if no provider is configured, the reservation is not
     *     payable, or Core is unreachable
     */
    public PaymentInitiation initiate(
            Long userId,
            Long reservationId,
            String paymentMethodId) {
        if (paymentGateway.clientConfiguration().isEmpty()) {
            throw new PaymentOperationException(
                    PaymentOperationException.Reason.PAYMENT_NOT_CONFIGURED);
        }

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
        payment = reconcileInitiationFence(payment, userId);
        return new PaymentInitiation(payment, initiated.created(), clientSecretFor(payment));
    }

    /**
     * Settles a payment previously returned by {@link #initiate}.
     *
     * <p>Idempotent by status: an already completed payment is returned unchanged rather than
     * charged twice, and a failed one is reported as declined. Both are ordinary outcomes of a
     * client retrying after a dropped response.
     *
     * <p>Eligibility is re-checked only while no provider session exists yet. Once one does, the
     * provider's result is authoritative and this method reports it — cancelling a charge the
     * provider has already accepted is a compensation Core performs, not something to decide here.
     *
     * @throws PaymentOperationException if the token is unknown or not owned by this user, if the
     *     payment is in a state that cannot be confirmed, or if the provider declines
     */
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

        if (payment.externalTransactionId() == null) {
            requireCurrentEligibility(payment, userId);
            payment = ensureGatewaySession(payment);
        }

        // Once a provider session exists, its terminal result is the financial fact. Core owns
        // the later decision to confirm the reservation or compensate a late successful charge.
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

        requireCurrentEligibility(result, userId);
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
        PaymentSnapshot attached =
                transactions.attachGatewaySession(
                        payment.paymentToken(),
                        payment.userId(),
                        session.externalTransactionId());
        if (attached.status() == PaymentStatus.COMPLETED) {
            return attached;
        }
        if (attached.status() != PaymentStatus.PENDING
                || !session.externalTransactionId().equals(attached.externalTransactionId())) {
            cancelProviderSession(payment.paymentToken(), session.externalTransactionId());
            throw new PaymentOperationException(
                    PaymentOperationException.Reason.PAYMENT_STATE_CONFLICT);
        }
        return attached;
    }

    private String clientSecretFor(PaymentSnapshot payment) {
        if (payment.status() != PaymentStatus.PENDING
                || payment.externalTransactionId() == null) {
            return null;
        }
        try {
            return paymentGateway.clientSecret(payment.externalTransactionId()).orElse(null);
        } catch (PaymentGatewayException exception) {
            throw mapGatewayFailure(exception);
        }
    }

    private PaymentSnapshot reconcileInitiationFence(PaymentSnapshot payment, Long userId) {
        if (payment.status() != PaymentStatus.PENDING
                || payment.externalTransactionId() == null) {
            return payment;
        }

        try {
            requireCurrentEligibility(payment, userId);
            return payment;
        } catch (PaymentOperationException exception) {
            if (!definitivelyClosed(exception.reason())) {
                throw exception;
            }

            cancelProviderSession(
                    payment.paymentToken(), payment.externalTransactionId());
            PaymentSnapshot cancelled =
                    transactions.cancelPending(
                            payment.paymentToken(),
                            payment.userId(),
                            "Reservation closed while the provider session was opening");
            if (cancelled.status() == PaymentStatus.COMPLETED) {
                return cancelled;
            }
            throw exception;
        }
    }

    private boolean definitivelyClosed(PaymentOperationException.Reason reason) {
        return switch (reason) {
            case CORE_NOT_FOUND,
                    CORE_FORBIDDEN,
                    CORE_EXPIRED,
                    CORE_NOT_PAYABLE,
                    OWNERSHIP_MISMATCH -> true;
            default -> false;
        };
    }

    private void cancelProviderSession(UUID idempotencyKey, String externalTransactionId) {
        try {
            paymentGateway.cancel(idempotencyKey, externalTransactionId);
        } catch (PaymentGatewayException exception) {
            throw mapGatewayFailure(exception);
        }
    }

    private PaymentEligibility fetchEligibility(Long reservationId) {
        return eligibilityClient.getEligibility(reservationId);
    }

    private void requireCurrentEligibility(PaymentSnapshot payment, Long userId) {
        try {
            PaymentEligibility eligibility = fetchEligibility(payment.reservationId());
            validateEligibility(
                    eligibility,
                    payment.reservationId(),
                    userId);
            validateSnapshot(payment, eligibility);
        } catch (CoreClientException exception) {
            throw mapCoreFailure(exception);
        }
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
                    case NOT_CONFIGURED ->
                            PaymentOperationException.Reason.PAYMENT_NOT_CONFIGURED;
                };
        return new PaymentOperationException(reason);
    }
}
