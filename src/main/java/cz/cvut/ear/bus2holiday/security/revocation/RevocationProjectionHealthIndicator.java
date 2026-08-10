package cz.cvut.ear.bus2holiday.security.revocation;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

import java.time.Duration;

/** Exposes cache-only versus PostgreSQL-fallback mode without changing pod liveness. */
@Component("revocationProjection")
public class RevocationProjectionHealthIndicator implements HealthIndicator {

    private final RevocationSyncState syncState;
    private final Duration cdcFreshness;

    public RevocationProjectionHealthIndicator(
            RevocationSyncState syncState,
            @Value("${app.auth.revocation.cdc-freshness:45s}") Duration cdcFreshness) {
        this.syncState = syncState;
        this.cdcFreshness = cdcFreshness;
    }

    @Override
    public Health health() {
        boolean authoritative = syncState.isAuthoritative(cdcFreshness);
        Health.Builder status = authoritative ? Health.up() : Health.status("DEGRADED");
        return status
                .withDetail(
                        "mode",
                        authoritative ? "LOCAL_PROJECTION" : "POSTGRESQL_FALLBACK")
                .withDetail("cdcBootstrapComplete", syncState.isCdcBootstrapComplete())
                .withDetail("lastReconciliation", String.valueOf(syncState.lastReconciliation()))
                .withDetail(
                        "lastCaughtUpCdcRecord",
                        String.valueOf(syncState.lastCaughtUpCdcRecord()))
                .build();
    }
}
