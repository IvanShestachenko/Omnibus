package cz.cvut.ear.bus2holiday.security.revocation;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** Tracks whether the local projection is recent enough to replace the normal DB lookup. */
@Component
public class RevocationSyncState {

    private final Clock clock = Clock.systemUTC();
    private final AtomicReference<Instant> lastReconciliation = new AtomicReference<>();
    private final AtomicReference<Instant> lastCaughtUpCdcRecord = new AtomicReference<>();
    private final AtomicBoolean reconciliationHealthy = new AtomicBoolean();
    private final AtomicBoolean cdcHealthy = new AtomicBoolean();
    private final AtomicBoolean projectionHealthy = new AtomicBoolean(true);
    private final AtomicBoolean cdcBootstrapComplete = new AtomicBoolean();
    private final AtomicLong projectionFailureGeneration = new AtomicLong();

    public synchronized long beginReconciliation() {
        reconciliationHealthy.set(false);
        cdcHealthy.set(false);
        return projectionFailureGeneration.get();
    }

    public synchronized void completeReconciliation(
            long failureGeneration, boolean completesCdcBootstrap) {
        lastReconciliation.set(clock.instant());
        projectionHealthy.set(true);
        if (projectionFailureGeneration.get() != failureGeneration) {
            projectionHealthy.set(false);
        }
        if (completesCdcBootstrap) {
            cdcBootstrapComplete.set(true);
        }
        reconciliationHealthy.set(true);
    }

    public synchronized void failReconciliation() {
        reconciliationHealthy.set(false);
    }

    public synchronized void markCdcCaughtUp(Instant recordTimestamp) {
        if (!reconciliationHealthy.get()) {
            return;
        }
        lastCaughtUpCdcRecord.accumulateAndGet(
                recordTimestamp,
                (current, candidate) -> current == null || candidate.isAfter(current)
                        ? candidate
                        : current);
        cdcHealthy.set(true);
    }

    public synchronized void markCdcUncertain() {
        cdcHealthy.set(false);
    }

    public synchronized void markProjectionUncertain() {
        projectionFailureGeneration.incrementAndGet();
        projectionHealthy.set(false);
    }

    public synchronized boolean isCdcBootstrapComplete() {
        return cdcBootstrapComplete.get();
    }

    public synchronized boolean isAuthoritative(Duration cdcFreshness) {
        Instant cdcRecord = lastCaughtUpCdcRecord.get();
        Instant reconciliation = lastReconciliation.get();
        return reconciliationHealthy.get()
                && cdcHealthy.get()
                && projectionHealthy.get()
                && cdcBootstrapComplete.get()
                && reconciliation != null
                && cdcRecord != null
                && !cdcRecord.isBefore(reconciliation)
                && !cdcRecord.isBefore(clock.instant().minus(cdcFreshness));
    }

    public synchronized Instant lastReconciliation() {
        return lastReconciliation.get();
    }

    public synchronized Instant lastCaughtUpCdcRecord() {
        return lastCaughtUpCdcRecord.get();
    }
}
