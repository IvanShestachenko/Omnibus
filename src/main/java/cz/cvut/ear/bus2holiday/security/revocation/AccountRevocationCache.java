package cz.cvut.ear.bus2holiday.security.revocation;

import com.fasterxml.jackson.databind.JsonNode;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.RemovalCause;
import cz.cvut.ear.bus2holiday.dao.UserRepository.AccountAccessSnapshot;
import cz.cvut.ear.bus2holiday.messaging.DatabaseChangeEvent;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Per-process projection of every account state needed to authorize a still-valid JWT.
 *
 * <p>Tokens are self-contained and live for twelve hours, so banning an account cannot take effect
 * by refusing to issue a new token — the one already in the user's browser stays cryptographically
 * valid. Something must therefore be consulted on each request. A database read per request would
 * put a query in front of every authenticated call, which is what this cache exists to avoid.
 *
 * <p>It is kept current by change-data capture rather than by expiry: a ban committed by any
 * replica reaches every other replica's cache as a CDC event, so the window between the ban and its
 * effect is a broadcast rather than a TTL. {@link #reconcileFrom} periodically rebuilds the
 * projection from a snapshot as a backstop against a missed event, using the WAL position to avoid
 * a snapshot overwriting a newer event that arrived while it was being loaded.
 *
 * <p>Bounded and TTL-limited, so a large user base cannot grow it without limit; an entry that is
 * absent simply means the next request pays for a lookup, not that access is denied.
 *
 * <p>Mutation is synchronized because CDC batches and periodic reconciliation both write, and the
 * WAL-boundary check would otherwise race with itself.
 */
@Component
public class AccountRevocationCache {

    private final Cache<Long, RevocationState> cache;
    private final RevocationSyncState syncState;
    private long snapshotWalBoundary = -1L;

    public AccountRevocationCache(
            RevocationSyncState syncState,
            @Value("${app.auth.revocation.maximum-size:100000}") long maximumSize,
            @Value("${app.auth.revocation.entry-ttl:48h}") Duration entryTtl) {
        if (maximumSize < 1) {
            throw new IllegalArgumentException("Revocation cache maximum size must be positive");
        }
        if (entryTtl.isNegative() || entryTtl.isZero()) {
            throw new IllegalArgumentException("Revocation cache TTL must be positive");
        }

        this.syncState = syncState;
        this.cache = Caffeine.newBuilder()
                .maximumSize(maximumSize)
                .expireAfterWrite(entryTtl)
                .executor(Runnable::run)
                .removalListener(this::onRemoval)
                .build();
    }

    public RevocationState stateFor(Long userId) {
        return userId == null ? null : cache.getIfPresent(userId);
    }

    public synchronized void apply(List<DatabaseChangeEvent> events) {
        events.stream()
                .filter(event -> "user".equals(event.table()))
                .forEach(this::apply);
    }

    public synchronized void reconcileFrom(Supplier<AccountRevocationSnapshot> snapshotLoader) {
        AccountRevocationSnapshot snapshot = snapshotLoader.get();
        Map<Long, RevocationState> currentStates = snapshot.accountStates().stream()
                .collect(
                        Collectors.toMap(
                                AccountAccessSnapshot::getId,
                                account -> Boolean.TRUE.equals(account.getBanned())
                                        ? RevocationState.BANNED
                                        : RevocationState.ACTIVE));
        currentStates.forEach(cache::put);
        cache.asMap().entrySet().removeIf(
                entry -> entry.getValue() != RevocationState.DELETED
                        && !currentStates.containsKey(entry.getKey()));
        snapshotWalBoundary = snapshot.logSequenceNumber();
    }

    private void apply(DatabaseChangeEvent event) {
        if (!List.of("c", "u", "d", "r").contains(event.operation())
                || event.logSequenceNumber() == null) {
            syncState.markProjectionUncertain();
            return;
        }
        // Debezium reports the XLogData start LSN, so equality can be the first post-snapshot event.
        if (event.logSequenceNumber() < snapshotWalBoundary) {
            return;
        }
        if ("d".equals(event.operation())) {
            Long userId = longValue(event.before(), "id");
            if (userId == null) {
                syncState.markProjectionUncertain();
                return;
            }
            cache.put(userId, RevocationState.DELETED);
            return;
        }

        Long userId = longValue(event.after(), "id");
        Boolean banned = booleanValue(event.after(), "is_banned");
        if (userId == null || banned == null) {
            syncState.markProjectionUncertain();
            return;
        }
        if (banned) {
            cache.put(userId, RevocationState.BANNED);
        } else {
            cache.asMap().compute(
                    userId,
                    (ignored, state) -> state == RevocationState.DELETED
                            ? state
                            : RevocationState.ACTIVE);
        }
    }

    private Long longValue(JsonNode node, String field) {
        if (node == null || !node.path(field).canConvertToLong()) {
            return null;
        }
        return node.path(field).longValue();
    }

    private Boolean booleanValue(JsonNode node, String field) {
        if (node == null || !node.path(field).isBoolean()) {
            return null;
        }
        return node.path(field).booleanValue();
    }

    private void onRemoval(Long userId, RevocationState state, RemovalCause cause) {
        if (userId != null
                && state != null
                && state != RevocationState.DELETED
                && cause.wasEvicted()) {
            syncState.markProjectionUncertain();
        }
    }
}
