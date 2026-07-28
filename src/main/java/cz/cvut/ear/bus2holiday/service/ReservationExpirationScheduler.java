package cz.cvut.ear.bus2holiday.service;

import cz.cvut.ear.bus2holiday.dao.ReservationRepository;
import cz.cvut.ear.bus2holiday.model.enums.ReservationStatus;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;

@Component
public class ReservationExpirationScheduler {

    private static final Logger LOG =
            LoggerFactory.getLogger(ReservationExpirationScheduler.class);
    private static final long EXPIRATION_CHECK_INTERVAL_MS = 60_000L;

    private final ReservationRepository reservationRepository;

    public ReservationExpirationScheduler(ReservationRepository reservationRepository) {
        this.reservationRepository = reservationRepository;
    }

    @Scheduled(
            fixedDelay = EXPIRATION_CHECK_INTERVAL_MS,
            initialDelay = EXPIRATION_CHECK_INTERVAL_MS)
    @Transactional
    public void expirePendingReservations() {
        OffsetDateTime cutoff =
                OffsetDateTime.now(ZoneOffset.UTC)
                        .minus(ReservationPaymentPolicy.PAYMENT_WINDOW);
        int expired =
                reservationRepository.expirePendingReservations(
                        ReservationStatus.PENDING, ReservationStatus.EXPIRED, cutoff);

        if (expired > 0) {
            LOG.info("Expired {} unpaid reservations", expired);
        }
    }
}
