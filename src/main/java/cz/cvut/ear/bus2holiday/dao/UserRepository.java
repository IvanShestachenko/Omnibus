package cz.cvut.ear.bus2holiday.dao;

import cz.cvut.ear.bus2holiday.model.User;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface UserRepository extends JpaRepository<User, Long> {

    Optional<User> findByEmail(String email);

    boolean existsByIdAndBannedFalse(Long id);

    @Query("SELECT u.id FROM User u WHERE u.banned = true AND u.bannedAt >= :since")
    List<Long> findBannedUserIdsSince(@Param("since") OffsetDateTime since);

    @Query(value = "SELECT id, is_banned AS banned FROM \"user\"", nativeQuery = true)
    List<AccountAccessSnapshot> findAllAccountAccessStates();

    interface AccountAccessSnapshot {
        Long getId();

        Boolean getBanned();
    }
}
