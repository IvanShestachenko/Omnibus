package cz.cvut.ear.bus2holiday.security.revocation;

import cz.cvut.ear.bus2holiday.messaging.CacheInvalidationHandler;
import cz.cvut.ear.bus2holiday.messaging.DatabaseChangeEvent;

import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class AccountRevocationInvalidationHandler implements CacheInvalidationHandler {

    private final AccountRevocationCache revocationCache;
    private final RevocationSyncState syncState;

    public AccountRevocationInvalidationHandler(
            AccountRevocationCache revocationCache,
            RevocationSyncState syncState) {
        this.revocationCache = revocationCache;
        this.syncState = syncState;
    }

    @Override
    public void handle(List<DatabaseChangeEvent> events) {
        revocationCache.apply(events);
    }

    @Override
    public void invalidateAll() {
        // Clearing access state could fail open. Keep it and use DB fallback until reconciliation.
        syncState.markProjectionUncertain();
    }
}
