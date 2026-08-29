package cz.cvut.ear.bus2holiday.service;

import cz.cvut.ear.bus2holiday.dao.PaymentCompletionReceiptRepository;
import cz.cvut.ear.bus2holiday.dao.ReservationRepository;
import cz.cvut.ear.bus2holiday.messaging.payment.PaymentCompletedEvent;
import cz.cvut.ear.bus2holiday.model.PaymentCompletionReceipt;
import cz.cvut.ear.bus2holiday.model.Reservation;
import cz.cvut.ear.bus2holiday.model.enums.CancelReason;
import cz.cvut.ear.bus2holiday.model.enums.PaymentCompletionOutcome;
import cz.cvut.ear.bus2holiday.model.enums.ReservationStatus;
import cz.cvut.ear.bus2holiday.model.enums.TripStatus;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.EnumSet;
import java.util.Set;

@Service
/**
 * Applies a completed payment, reported by the Payment Service over CDC, to its reservation.
 *
 * <p>Money has already moved by the time this runs, so refusing an event is not an option: every
 * outcome must be either a confirmed reservation or a refund. A payment that arrives for a
 * reservation that no longer exists, belongs to someone else, or has already been cancelled is
 * therefore recorded as {@code REFUND_REQUIRED} rather than discarded, and the refund is enqueued
 * for the Payment Service to execute.
 *
 * <h2>Exactly-once over an at-least-once transport</h2>
 *
 * Kafka redelivers, and a consumer restart replays from the last committed offset, so the same
 * payment will be seen more than once. A {@link cz.cvut.ear.bus2holiday.model.PaymentCompletionReceipt}
 * keyed by payment ID makes the effect idempotent: a second delivery returns the recorded outcome
 * instead of confirming twice. The receipt also detects a genuine conflict — the same payment ID
 * arriving with different details is a data-integrity fault and fails loudly rather than being
 * silently accepted.
 *
 * <p>The reservation is loaded {@code FOR UPDATE}, so a concurrent cancellation cannot interleave
 * between the status check and the confirmation.
 *
 * <p>Patterns: the consumer side of the <b>Transactional Outbox</b> the Payment Service writes to,
 * and the receipt is the idempotency record that makes it safe.
 */
public class ReservationPaymentCompletionService {

    private static final Set<TripStatus> CONFIRMABLE_TRIP_STATUSES =
            EnumSet.of(TripStatus.SCHEDULED, TripStatus.IN_PROGRESS);

    private final ReservationRepository reservationRepository;
    private final PaymentCompletionReceiptRepository receiptRepository;
    private final PaymentRefundCommandService refundCommandService;

    public ReservationPaymentCompletionService(
            ReservationRepository reservationRepository,
            PaymentCompletionReceiptRepository receiptRepository,
            PaymentRefundCommandService refundCommandService) {
        this.reservationRepository = reservationRepository;
        this.receiptRepository = receiptRepository;
        this.refundCommandService = refundCommandService;
    }

    @Transactional
    public Result apply(PaymentCompletedEvent payment) {
        PaymentCompletionReceipt existing =
                receiptRepository.findById(payment.paymentId()).orElse(null);
        if (existing != null) {
            if (!existing.matches(payment)) {
                throw new IllegalStateException(
                        "Payment CDC identity conflict for payment " + payment.paymentId());
            }
            if (existing.getOutcome() == PaymentCompletionOutcome.REFUND_REQUIRED) {
                refundCommandService.enqueueRefundRequired(existing);
            }
            return Result.replayed(existing);
        }

        Reservation reservation =
                reservationRepository.findByIdForUpdate(payment.reservationId()).orElse(null);
        if (reservation == null) {
            return record(
                    payment,
                    Result.refundRequired("reservation_not_found", null, null));
        }

        if (!matchesReservation(payment, reservation)) {
            return record(
                    payment,
                    Result.refundRequired(
                            "payment_reservation_mismatch",
                            reservation.getStatus(),
                            reservation.getTrip().getStatus()));
        }

        ReservationStatus reservationStatus = reservation.getStatus();
        TripStatus tripStatus = reservation.getTrip().getStatus();
        if (reservation.getUser().isBanned()) {
            return record(
                    payment,
                    Result.refundRequired(
                            "reservation_owner_inactive",
                            reservationStatus,
                            tripStatus));
        }

        if (reservationStatus == ReservationStatus.CONFIRMED
                || reservationStatus == ReservationStatus.COMPLETED) {
            String reason =
                    receiptRepository.existsByReservationIdAndOutcome(
                                    payment.reservationId(), PaymentCompletionOutcome.CONFIRMED)
                            ? "reservation_already_paid"
                            : "reservation_already_settled_without_receipt";
            return record(
                    payment,
                    Result.refundRequired(
                            reason,
                            reservationStatus,
                            tripStatus));
        }

        if (reservationStatus != ReservationStatus.PENDING) {
            return record(
                    payment,
                    Result.refundRequired(
                            "reservation_not_payable",
                            reservationStatus,
                            tripStatus));
        }

        if (reservation.getCreatedAt() == null
                || !payment.paidAt()
                        .isBefore(
                                reservation
                                        .getCreatedAt()
                                        .plus(ReservationPaymentPolicy.PAYMENT_WINDOW))) {
            reservation.setStatus(ReservationStatus.TIMED_OUT);
            return record(
                    payment,
                    Result.refundRequired(
                            "payment_after_reservation_deadline",
                            ReservationStatus.TIMED_OUT,
                            tripStatus));
        }

        if (CONFIRMABLE_TRIP_STATUSES.contains(tripStatus)) {
            reservation.setStatus(ReservationStatus.CONFIRMED);
            return record(payment, Result.confirmed(tripStatus));
        }

        if (tripStatus == TripStatus.CANCELLED) {
            reservation.setStatus(ReservationStatus.CANCELLED);
            reservation.setCancelReason(CancelReason.TRIP_CANCELLED_DURING_PAYMENT);
        }
        return record(
                payment,
                Result.refundRequired(
                        "trip_not_payable",
                        reservation.getStatus(),
                        tripStatus));
    }

    private boolean matchesReservation(
            PaymentCompletedEvent payment, Reservation reservation) {
        return reservation.getUser().getId().equals(payment.userId())
                && reservation.getTotalAmount().compareTo(payment.amount()) == 0
                && reservation.getCurrency().equals(payment.currency());
    }

    private Result record(PaymentCompletedEvent payment, Result result) {
        PaymentCompletionReceipt receipt =
                result.outcome() == PaymentCompletionOutcome.CONFIRMED
                        ? PaymentCompletionReceipt.confirmed(payment, result.tripStatus())
                        : PaymentCompletionReceipt.refundRequired(
                                payment,
                                result.reason(),
                                result.reservationStatus(),
                                result.tripStatus());
        receiptRepository.save(receipt);
        if (result.outcome() == PaymentCompletionOutcome.REFUND_REQUIRED) {
            refundCommandService.enqueueRefundRequired(receipt);
        }
        return result;
    }

    public record Result(
            PaymentCompletionOutcome outcome,
            String reason,
            ReservationStatus reservationStatus,
            TripStatus tripStatus,
            boolean replayed) {

        private static Result confirmed(TripStatus tripStatus) {
            return new Result(
                    PaymentCompletionOutcome.CONFIRMED,
                    null,
                    ReservationStatus.CONFIRMED,
                    tripStatus,
                    false);
        }

        private static Result refundRequired(
                String reason,
                ReservationStatus reservationStatus,
                TripStatus tripStatus) {
            return new Result(
                    PaymentCompletionOutcome.REFUND_REQUIRED,
                    reason,
                    reservationStatus,
                    tripStatus,
                    false);
        }

        private static Result replayed(PaymentCompletionReceipt receipt) {
            return new Result(
                    receipt.getOutcome(),
                    receipt.getReason(),
                    receipt.getReservationStatus(),
                    receipt.getTripStatus(),
                    true);
        }
    }
}
