package cz.cvut.ear.bus2holiday.security.revocation;

import cz.cvut.ear.bus2holiday.dao.UserRepository.AccountAccessSnapshot;

import java.util.List;

/** Consistent account-state snapshot and the PostgreSQL WAL boundary it covers. */
public record AccountRevocationSnapshot(
        long logSequenceNumber,
        List<AccountAccessSnapshot> accountStates) {

    public AccountRevocationSnapshot {
        accountStates = List.copyOf(accountStates);
    }
}
