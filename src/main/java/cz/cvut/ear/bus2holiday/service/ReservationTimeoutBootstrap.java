package cz.cvut.ear.bus2holiday.service;

import cz.cvut.ear.bus2holiday.dao.ReservationRepository;
import cz.cvut.ear.bus2holiday.dao.projection.ReservationTimeoutCandidate;
import cz.cvut.ear.bus2holiday.model.enums.ReservationStatus;
import cz.cvut.ear.bus2holiday.reservation.timeout.ReservationTimeoutTaskScheduler;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Component
@ConditionalOnProperty(
        prefix = "app.reservation-timeout",
        name = "enabled",
        havingValue = "true")
public class ReservationTimeoutBootstrap {

    private static final Logger LOG = LoggerFactory.getLogger(ReservationTimeoutBootstrap.class);

    private final ReservationRepository reservationRepository;
    private final ReservationTimeoutTaskScheduler timeoutTaskScheduler;

    public ReservationTimeoutBootstrap(
            ReservationRepository reservationRepository,
            ReservationTimeoutTaskScheduler timeoutTaskScheduler) {
        this.reservationRepository = reservationRepository;
        this.timeoutTaskScheduler = timeoutTaskScheduler;
    }

    @EventListener(ApplicationReadyEvent.class)
    @Transactional(readOnly = true)
    public void restorePendingTimeoutTasks() {
        int restored = reconcilePendingTimeoutTasks();
        LOG.info("Reconciled {} pending reservation timeout task(s) at startup", restored);
    }

    @Scheduled(
            fixedDelayString = "${app.reservation-timeout.reconciliation-interval:60s}",
            initialDelayString = "${app.reservation-timeout.reconciliation-interval:60s}")
    @Transactional(readOnly = true)
    public void reconcilePendingTimeoutTasksPeriodically() {
        int restored = reconcilePendingTimeoutTasks();
        LOG.debug("Reconciled {} pending reservation timeout task(s)", restored);
    }

    private int reconcilePendingTimeoutTasks() {
        List<ReservationTimeoutCandidate> pending =
                reservationRepository.findTimeoutCandidatesByStatus(ReservationStatus.PENDING);
        int scheduled = 0;
        for (ReservationTimeoutCandidate candidate : pending) {
            if (candidate.getCreatedAt() == null) {
                LOG.atError()
                        .addKeyValue("reservation.id", candidate.getId())
                        .log("Pending reservation has no creation timestamp; timeout not restored");
                continue;
            }
            timeoutTaskScheduler.schedule(
                    candidate.getId(),
                    candidate.getCreatedAt().plus(ReservationPaymentPolicy.PAYMENT_WINDOW));
            scheduled++;
        }
        return scheduled;
    }
}
