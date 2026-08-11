package cz.cvut.ear.bus2holiday.service;

import cz.cvut.ear.bus2holiday.dao.PaymentRepository;
import cz.cvut.ear.bus2holiday.dao.ReservationRepository;
import cz.cvut.ear.bus2holiday.exception.ForbiddenException;
import cz.cvut.ear.bus2holiday.exception.ReservationExpiredException;
import cz.cvut.ear.bus2holiday.exception.ReservationNotFoundException;
import cz.cvut.ear.bus2holiday.model.Payment;
import cz.cvut.ear.bus2holiday.model.Reservation;
import cz.cvut.ear.bus2holiday.model.enums.PaymentStatus;
import cz.cvut.ear.bus2holiday.model.enums.ReservationStatus;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

@Service
public class PaymentService {

    private final PaymentRepository paymentRepo;
    private final ReservationRepository reservationRepo;

    public PaymentService(PaymentRepository paymentRepo, ReservationRepository reservationRepo) {
        this.paymentRepo = paymentRepo;
        this.reservationRepo = reservationRepo;
    }

    @Transactional(noRollbackFor = ReservationExpiredException.class)
    public void payReservation(Long reservationId, Long userId) {
        Reservation reservation = findReservationForUpdate(reservationId);

        if (!reservation.getUser().getId().equals(userId)) {
            throw new ForbiddenException("You can only pay for your own reservations");
        }

        List<Payment> existingPayments = paymentRepo.findByReservationId(reservationId);
        boolean hasCompletedPayment =
                existingPayments.stream()
                        .anyMatch(payment -> payment.getStatus() == PaymentStatus.COMPLETED);

        if (reservation.getStatus() == ReservationStatus.CONFIRMED && hasCompletedPayment) {
            return;
        }

        if (reservation.getStatus() != ReservationStatus.PENDING) {
            throw new IllegalStateException(
                    "Reservation is not in PENDING state. Current status: "
                            + reservation.getStatus());
        }

        if (hasCompletedPayment) {
            reservation.setStatus(ReservationStatus.CONFIRMED);
            reservationRepo.save(reservation);
            return;
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        OffsetDateTime paymentCutoff =
                now.minus(ReservationPaymentPolicy.PAYMENT_WINDOW);
        if (reservation.getCreatedAt() == null
                || !reservation.getCreatedAt().isAfter(paymentCutoff)) {
            boolean cancelledPayment = false;
            for (Payment payment : existingPayments) {
                if (payment.getStatus() == PaymentStatus.PENDING
                        || payment.getStatus() == PaymentStatus.PROCESSING) {
                    payment.setStatus(PaymentStatus.CANCELLED);
                    payment.setGatewayResponse(
                            "{\"status\":\"cancelled\",\"reason\":\"reservation_expired\",\"mock\":true}");
                    cancelledPayment = true;
                }
            }
            if (cancelledPayment) {
                paymentRepo.saveAll(existingPayments);
            }

            reservation.setStatus(ReservationStatus.EXPIRED);
            reservationRepo.save(reservation);
            throw new ReservationExpiredException(
                    "The 15-minute payment window has expired");
        }

        boolean hasPaymentInProgress =
                existingPayments.stream()
                        .anyMatch(
                                payment ->
                                        payment.getStatus() == PaymentStatus.PENDING
                                                || payment.getStatus()
                                                        == PaymentStatus.PROCESSING);
        if (hasPaymentInProgress) {
            throw new IllegalStateException("A payment is already in progress");
        }

        String transactionId = UUID.randomUUID().toString();

        Payment payment = new Payment();
        payment.setReservationId(reservation.getId());
        payment.setUserId(reservation.getUser().getId());
        payment.setAmount(reservation.getTotalAmount());
        // Reservation totals are calculated and persisted in the application's EUR base currency.
        // User currency preferences are presentation-only until an authoritative FX service exists.
        payment.setCurrency("EUR");
        payment.setStatus(PaymentStatus.COMPLETED);
        payment.setTransactionId(transactionId);
        payment.setPaidAt(now);
        payment.setGatewayResponse("{\"status\": \"success\", \"mock\": true}");

        paymentRepo.save(payment);

        reservation.setStatus(ReservationStatus.CONFIRMED);
        reservationRepo.save(reservation);
    }

    private Reservation findReservationForUpdate(Long reservationId) {
        return reservationRepo
                .findByIdForUpdate(reservationId)
                .orElseThrow(() -> new ReservationNotFoundException(reservationId));
    }
}
