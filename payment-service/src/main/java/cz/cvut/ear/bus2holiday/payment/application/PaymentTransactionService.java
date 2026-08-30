package cz.cvut.ear.bus2holiday.payment.application;

import cz.cvut.ear.bus2holiday.payment.domain.Payment;
import cz.cvut.ear.bus2holiday.payment.domain.PaymentStatus;
import cz.cvut.ear.bus2holiday.payment.gateway.GatewayPaymentState;
import cz.cvut.ear.bus2holiday.payment.persistence.PaymentRepository;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
/**
 * Persistence boundary for payments — every state transition a payment can undergo, and nothing
 * else.
 *
 * <p>Split out from {@link PaymentApplicationService} so that orchestration and storage have
 * separate transaction boundaries. That separation is what allows the orchestration to call an
 * external payment provider <em>without</em> holding a database transaction open across a network
 * call: each write here commits on its own, and a slow provider ties up a connection for the call
 * only, not for the whole flow.
 *
 * <p>{@link #createOrReuse} is the reason a retry is safe. A payment already active for a
 * reservation is returned instead of a second one being created, so a client retrying after a lost
 * response resumes its original attempt rather than opening a parallel charge for the same seat.
 *
 * <p>Reads are marked {@code readOnly}, which lets the driver skip dirty-checking and lets a
 * replica serve them if one is ever added.
 */
public class PaymentTransactionService {

    private static final Set<PaymentStatus> ACTIVE_STATUSES =
            EnumSet.of(PaymentStatus.PENDING, PaymentStatus.COMPLETED);

    private final PaymentRepository paymentRepository;

    public PaymentTransactionService(PaymentRepository paymentRepository) {
        this.paymentRepository = paymentRepository;
    }

    @Transactional
    public InitiatedPayment createOrReuse(
            Long reservationId,
            Long userId,
            BigDecimal amount,
            String paymentMethodId) {
        Optional<Payment> active =
                paymentRepository.findFirstByReservationIdAndStatusIn(
                        reservationId,
                        ACTIVE_STATUSES);
        if (active.isPresent()) {
            return reusable(active.get(), userId, paymentMethodId);
        }

        Payment payment = Payment.pending(reservationId, userId, amount, paymentMethodId);
        return new InitiatedPayment(
                PaymentSnapshot.from(paymentRepository.saveAndFlush(payment)),
                true);
    }

    @Transactional(readOnly = true)
    public Optional<InitiatedPayment> findReusableActive(
            Long reservationId,
            Long userId,
            String paymentMethodId) {
        return paymentRepository
                .findFirstByReservationIdAndStatusIn(reservationId, ACTIVE_STATUSES)
                .map(payment -> reusable(payment, userId, paymentMethodId));
    }

    @Transactional(readOnly = true)
    public Optional<PaymentSnapshot> findOwned(UUID paymentToken, Long userId) {
        return paymentRepository
                .findByPaymentTokenAndUserId(paymentToken, userId)
                .map(PaymentSnapshot::from);
    }

    @Transactional(readOnly = true)
    public Optional<PaymentSnapshot> findActiveByReservationId(Long reservationId) {
        return paymentRepository
                .findFirstByReservationIdAndStatusIn(reservationId, ACTIVE_STATUSES)
                .map(PaymentSnapshot::from);
    }

    @Transactional
    public PaymentSnapshot attachGatewaySession(
            UUID paymentToken,
            Long userId,
            String externalTransactionId) {
        Payment payment = ownedForUpdate(paymentToken, userId);
        if (payment.getStatus() == PaymentStatus.PENDING) {
            payment.recordGatewaySession(externalTransactionId);
        }
        return PaymentSnapshot.from(payment);
    }

    @Transactional
    public PaymentSnapshot failPending(
            UUID paymentToken,
            Long userId,
            String safeReason) {
        Payment payment = ownedForUpdate(paymentToken, userId);
        if (payment.getStatus() == PaymentStatus.PENDING) {
            payment.fail(safeReason);
        }
        return PaymentSnapshot.from(payment);
    }

    @Transactional
    public PaymentSnapshot cancelPending(
            UUID paymentToken,
            Long userId,
            String safeReason) {
        Payment payment = ownedForUpdate(paymentToken, userId);
        if (payment.getStatus() == PaymentStatus.PENDING) {
            payment.cancel(safeReason);
        }
        return PaymentSnapshot.from(payment);
    }

    @Transactional
    public PaymentSnapshot applyGatewayResult(
            UUID paymentToken,
            Long userId,
            GatewayPaymentState gatewayState) {
        Payment payment = ownedForUpdate(paymentToken, userId);
        if (payment.getStatus() != PaymentStatus.PENDING) {
            return PaymentSnapshot.from(payment);
        }

        switch (gatewayState) {
            case SUCCEEDED -> payment.complete();
            case DECLINED -> payment.fail("Payment method was declined");
            case CANCELLED -> payment.cancel("Payment provider session was cancelled");
            case REQUIRES_ACTION -> {
                return PaymentSnapshot.from(payment);
            }
        }
        return PaymentSnapshot.from(payment);
    }

    private InitiatedPayment reusable(
            Payment payment,
            Long userId,
            String paymentMethodId) {
        if (!payment.getUserId().equals(userId)
                || !payment.getPaymentMethodId().equals(paymentMethodId)) {
            throw new PaymentOperationException(
                    PaymentOperationException.Reason.PAYMENT_ALREADY_IN_PROGRESS);
        }
        return new InitiatedPayment(PaymentSnapshot.from(payment), false);
    }

    private Payment ownedForUpdate(UUID paymentToken, Long userId) {
        return paymentRepository
                .findOwnedForUpdate(paymentToken, userId)
                .orElseThrow(
                        () ->
                                new PaymentOperationException(
                                        PaymentOperationException.Reason.PAYMENT_NOT_FOUND));
    }
}
