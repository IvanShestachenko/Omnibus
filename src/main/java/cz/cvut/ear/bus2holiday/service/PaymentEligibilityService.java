package cz.cvut.ear.bus2holiday.service;

import cz.cvut.ear.bus2holiday.dao.ReservationRepository;
import cz.cvut.ear.bus2holiday.dao.projection.PaymentEligibilityProjection;
import cz.cvut.ear.bus2holiday.dto.response.InternalPaymentEligibilityResponse;
import cz.cvut.ear.bus2holiday.exception.ForbiddenException;
import cz.cvut.ear.bus2holiday.exception.PaymentEligibilityExpiredException;
import cz.cvut.ear.bus2holiday.exception.PaymentNotAllowedException;
import cz.cvut.ear.bus2holiday.exception.ReservationNotFoundException;
import cz.cvut.ear.bus2holiday.model.Reservation;
import cz.cvut.ear.bus2holiday.model.enums.ReservationStatus;
import cz.cvut.ear.bus2holiday.model.enums.TripStatus;
import cz.cvut.ear.bus2holiday.security.revocation.AccountAccessDecisionService;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.Set;

@Service
public class PaymentEligibilityService {

    private static final Set<TripStatus> PAYABLE_TRIP_STATUSES =
            EnumSet.of(TripStatus.SCHEDULED, TripStatus.IN_PROGRESS);

    private final ReservationRepository reservationRepository;
    private final AccountAccessDecisionService accountAccessDecisionService;

    public PaymentEligibilityService(
            ReservationRepository reservationRepository,
            AccountAccessDecisionService accountAccessDecisionService) {
        this.reservationRepository = reservationRepository;
        this.accountAccessDecisionService = accountAccessDecisionService;
    }

    @Transactional(readOnly = true)
    public InternalPaymentEligibilityResponse getEligibility(Long reservationId) {
        PaymentEligibilityProjection reservation =
                reservationRepository
                        .findPaymentEligibilityById(reservationId)
                        .orElseThrow(() -> new ReservationNotFoundException(reservationId));

        if (!accountAccessDecisionService.isAccountActive(reservation.getUserId())) {
            throw new ForbiddenException("Reservation owner cannot initiate payments");
        }

        if (hasTerminalExpiryStatus(reservation)) {
            throw new PaymentEligibilityExpiredException(
                    "The reservation payment window has expired");
        }

        if (reservation.getStatus() != ReservationStatus.PENDING) {
            throw new PaymentNotAllowedException(
                    "Reservation is not payable in status " + reservation.getStatus());
        }

        if (hasElapsedPaymentWindow(reservation)) {
            throw new PaymentEligibilityExpiredException(
                    "The reservation payment window has expired");
        }

        if (!PAYABLE_TRIP_STATUSES.contains(reservation.getTripStatus())) {
            throw new PaymentNotAllowedException(
                    "Trip is not payable in status " + reservation.getTripStatus());
        }

        return new InternalPaymentEligibilityResponse(
                reservation.getId(),
                reservation.getAmount(),
                Reservation.BASE_CURRENCY,
                reservation.getUserId(),
                reservation.getStatus(),
                reservation.getTripStatus());
    }

    private boolean hasTerminalExpiryStatus(PaymentEligibilityProjection reservation) {
        return reservation.getStatus() == ReservationStatus.EXPIRED
                || reservation.getStatus() == ReservationStatus.TIMED_OUT;
    }

    private boolean hasElapsedPaymentWindow(PaymentEligibilityProjection reservation) {
        OffsetDateTime createdAt = reservation.getCreatedAt();
        OffsetDateTime cutoff =
                OffsetDateTime.now(ZoneOffset.UTC).minus(ReservationPaymentPolicy.PAYMENT_WINDOW);
        return createdAt == null || !createdAt.isAfter(cutoff);
    }
}
