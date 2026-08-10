package cz.cvut.ear.bus2holiday.security.revocation;

import cz.cvut.ear.bus2holiday.dao.UserRepository;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;

/** Chooses the local projection on the healthy path and PostgreSQL as a fail-closed fallback. */
@Service
public class AccountAccessDecisionService {

    private final AccountRevocationCache revocationCache;
    private final RevocationSyncState syncState;
    private final UserRepository userRepository;
    private final Duration cdcFreshness;

    public AccountAccessDecisionService(
            AccountRevocationCache revocationCache,
            RevocationSyncState syncState,
            UserRepository userRepository,
            @Value("${app.auth.revocation.cdc-freshness:45s}") Duration cdcFreshness) {
        if (cdcFreshness.isNegative() || cdcFreshness.isZero()) {
            throw new IllegalArgumentException("Revocation CDC freshness must be positive");
        }
        this.revocationCache = revocationCache;
        this.syncState = syncState;
        this.userRepository = userRepository;
        this.cdcFreshness = cdcFreshness;
    }

    public boolean isAccountActive(Long userId) {
        if (userId == null) {
            return false;
        }
        RevocationState state = revocationCache.stateFor(userId);
        if (state == RevocationState.BANNED || state == RevocationState.DELETED) {
            return false;
        }
        if (syncState.isAuthoritative(cdcFreshness)) {
            return state == RevocationState.ACTIVE;
        }
        return userRepository.existsByIdAndBannedFalse(userId);
    }
}
