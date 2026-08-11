package cz.cvut.ear.bus2holiday.security.revocation;

import cz.cvut.ear.bus2holiday.dao.UserRepository;

import jakarta.persistence.EntityManager;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Loads account state together with a WAL boundary while account writes are briefly blocked. */
@Service
public class AccountRevocationSnapshotLoader {

    private final EntityManager entityManager;
    private final UserRepository userRepository;

    public AccountRevocationSnapshotLoader(
            EntityManager entityManager,
            UserRepository userRepository) {
        this.entityManager = entityManager;
        this.userRepository = userRepository;
    }

    @Transactional
    public AccountRevocationSnapshot load() {
        // SHARE waits for current user writes and blocks new ones until this short transaction ends.
        entityManager.createNativeQuery("LOCK TABLE \"user\" IN SHARE MODE").executeUpdate();
        Number walBoundary = (Number) entityManager
                .createNativeQuery(
                        "SELECT CAST(pg_current_wal_insert_lsn() - '0/0'::pg_lsn AS bigint)")
                .getSingleResult();
        return new AccountRevocationSnapshot(
                walBoundary.longValue(),
                userRepository.findAllAccountAccessStates());
    }
}
