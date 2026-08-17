package cz.cvut.ear.bus2holiday.dao;

import cz.cvut.ear.bus2holiday.dao.projection.PaymentEligibilityProjection;
import cz.cvut.ear.bus2holiday.dao.projection.ReservationTimeoutCandidate;
import cz.cvut.ear.bus2holiday.model.Reservation;
import cz.cvut.ear.bus2holiday.model.enums.ReservationStatus;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface ReservationRepository extends JpaRepository<Reservation, Long> {
    List<Reservation> findByUserId(Long userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM Reservation r WHERE r.id = :id")
    Optional<Reservation> findByIdForUpdate(@Param("id") Long id);

    @Query("""
            SELECT r.id AS id,
                   r.totalAmount AS amount,
                   r.user.id AS userId,
                   r.status AS status,
                   r.trip.status AS tripStatus,
                   r.createdAt AS createdAt
            FROM Reservation r
            WHERE r.id = :id
            """)
    Optional<PaymentEligibilityProjection> findPaymentEligibilityById(@Param("id") Long id);

    @Query("""
            SELECT r.id AS id, r.createdAt AS createdAt
            FROM Reservation r
            WHERE r.status = :status
            """)
    List<ReservationTimeoutCandidate> findTimeoutCandidatesByStatus(
            @Param("status") ReservationStatus status);

}
