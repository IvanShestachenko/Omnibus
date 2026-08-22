package cz.cvut.ear.bus2holiday.reservation.timeout;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class ReservationTimeoutRegistrationListener {

    private static final Logger LOG =
            LoggerFactory.getLogger(ReservationTimeoutRegistrationListener.class);

    private final ReservationTimeoutTaskScheduler timeoutTaskScheduler;

    public ReservationTimeoutRegistrationListener(
            ReservationTimeoutTaskScheduler timeoutTaskScheduler) {
        this.timeoutTaskScheduler = timeoutTaskScheduler;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void register(ReservationTimeoutRequestedEvent event) {
        try {
            timeoutTaskScheduler.schedule(event.reservationId(), event.expiresAt());
        } catch (RuntimeException exception) {
            // PostgreSQL has already committed. The periodic reconciliation repairs the task
            // after Redis recovers; readiness exposes the scheduler failure meanwhile.
            LOG.atError()
                    .addKeyValue("event.action", "reservation_timeout_registration_failed")
                    .addKeyValue("reservation.id", event.reservationId())
                    .setCause(exception)
                    .log("Reservation timeout will be restored by reconciliation");
        }
    }
}
