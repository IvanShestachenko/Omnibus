package cz.cvut.ear.bus2holiday.service;

import cz.cvut.ear.bus2holiday.dao.ReservationRepository;
import cz.cvut.ear.bus2holiday.messaging.payment.PaymentCompletedEvent;
import cz.cvut.ear.bus2holiday.model.Reservation;
import cz.cvut.ear.bus2holiday.model.enums.CancelReason;
import cz.cvut.ear.bus2holiday.model.enums.ReservationStatus;
import cz.cvut.ear.bus2holiday.model.enums.TripStatus;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.EnumSet;
import java.util.Set;

@Service
public class ReservationPaymentCompletionService {

    private static final Set<TripStatus> CONFIRMABLE_TRIP_STATUSES =
            EnumSet.of(TripStatus.SCHEDULED, TripStatus.IN_PROGRESS);

    private final ReservationRepository reservationRepository;

    public ReservationPaymentCompletionService(ReservationRepository reservationRepository) {
        this.reservationRepository = reservationRepository;
    }

    @Transactional
    public Result apply(PaymentCompletedEvent payment) {
        Reservation reservation =
                reservationRepository.findByIdForUpdate(payment.reservationId()).orElse(null);
        if (reservation == null) {
            return Result.refundRequired("reservation_not_found", null, null);
        }

        if (!matchesReservation(payment, reservation)) {
            return Result.refundRequired(
                    "payment_reservation_mismatch",
                    reservation.getStatus(),
                    reservation.getTrip().getStatus());
        }

        ReservationStatus reservationStatus = reservation.getStatus();
        if (reservationStatus == ReservationStatus.CONFIRMED
                || reservationStatus == ReservationStatus.COMPLETED) {
            return Result.duplicate(
                    reservationStatus,
                    reservation.getTrip().getStatus());
        }

        if (reservationStatus != ReservationStatus.PENDING) {
            return Result.refundRequired(
                    "reservation_not_payable",
                    reservationStatus,
                    reservation.getTrip().getStatus());
        }

        TripStatus tripStatus = reservation.getTrip().getStatus();
        if (CONFIRMABLE_TRIP_STATUSES.contains(tripStatus)) {
            reservation.setStatus(ReservationStatus.CONFIRMED);
            return Result.confirmed(tripStatus);
        }

        if (tripStatus == TripStatus.CANCELLED) {
            reservation.setStatus(ReservationStatus.CANCELLED);
            reservation.setCancelReason(CancelReason.TRIP_CANCELLED_DURING_PAYMENT);
        }
        return Result.refundRequired(
                "trip_not_payable",
                reservation.getStatus(),
                tripStatus);
    }

    private boolean matchesReservation(
            PaymentCompletedEvent payment, Reservation reservation) {
        return reservation.getUser().getId().equals(payment.userId())
                && reservation.getTotalAmount().compareTo(payment.amount()) == 0
                && reservation.getCurrency().equals(payment.currency());
    }

    public enum Outcome {
        CONFIRMED,
        DUPLICATE,
        REFUND_REQUIRED
    }

    public record Result(
            Outcome outcome,
            String reason,
            ReservationStatus reservationStatus,
            TripStatus tripStatus) {

        private static Result confirmed(TripStatus tripStatus) {
            return new Result(
                    Outcome.CONFIRMED,
                    null,
                    ReservationStatus.CONFIRMED,
                    tripStatus);
        }

        private static Result duplicate(
                ReservationStatus reservationStatus, TripStatus tripStatus) {
            return new Result(Outcome.DUPLICATE, null, reservationStatus, tripStatus);
        }

        private static Result refundRequired(
                String reason,
                ReservationStatus reservationStatus,
                TripStatus tripStatus) {
            return new Result(
                    Outcome.REFUND_REQUIRED,
                    reason,
                    reservationStatus,
                    tripStatus);
        }
    }
}
