package cz.cvut.ear.bus2holiday.security.revocation;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.EventListener;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(prefix = "app.cdc", name = "enabled", havingValue = "true")
public class RevocationCacheReconciler {

    private static final Logger LOG = LoggerFactory.getLogger(RevocationCacheReconciler.class);

    private final AccountRevocationCache revocationCache;
    private final AccountRevocationSnapshotLoader snapshotLoader;
    private final RevocationSyncState syncState;

    public RevocationCacheReconciler(
            AccountRevocationCache revocationCache,
            AccountRevocationSnapshotLoader snapshotLoader,
            RevocationSyncState syncState) {
        this.revocationCache = revocationCache;
        this.snapshotLoader = snapshotLoader;
        this.syncState = syncState;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void initialize() {
        reconcile();
    }

    @Scheduled(
            fixedDelayString = "${app.auth.revocation.reconcile-interval:12h}",
            initialDelayString = "${app.auth.revocation.reconcile-interval:12h}")
    public synchronized void reconcile() {
        reconcile(false);
    }

    public synchronized boolean reconcileAfterCdcBootstrap() {
        return reconcile(true);
    }

    private boolean reconcile(boolean completesCdcBootstrap) {
        long failureGeneration = syncState.beginReconciliation();
        try {
            revocationCache.reconcileFrom(snapshotLoader::load);
            syncState.completeReconciliation(failureGeneration, completesCdcBootstrap);
            LOG.info(
                    "Reconciled local account revocation cache from PostgreSQL{}",
                    completesCdcBootstrap ? " after CDC bootstrap" : "");
            return true;
        } catch (RuntimeException ex) {
            syncState.failReconciliation();
            LOG.error("Could not reconcile account revocation cache; DB fallback remains active", ex);
            return false;
        }
    }
}
