package cz.cvut.ear.bus2holiday.payment.persistence;

import cz.cvut.ear.bus2holiday.payment.domain.Payment;
import cz.cvut.ear.bus2holiday.payment.domain.PaymentStatus;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PaymentRepository extends JpaRepository<Payment, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select payment from Payment payment where payment.id = :paymentId")
    Optional<Payment> findByIdForUpdate(@Param("paymentId") UUID paymentId);

    Optional<Payment> findByPaymentTokenAndUserId(UUID paymentToken, Long userId);

    Optional<Payment> findFirstByReservationIdAndStatusIn(
            Long reservationId, Collection<PaymentStatus> statuses);

    Optional<Payment> findFirstByReservationIdOrderByCreatedAtDesc(Long reservationId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
            """
            select payment
            from Payment payment
            where payment.paymentToken = :paymentToken
              and payment.userId = :userId
            """)
    Optional<Payment> findOwnedForUpdate(
            @Param("paymentToken") UUID paymentToken,
            @Param("userId") Long userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
            """
            select payment
            from Payment payment
            where payment.externalTransactionId = :externalTransactionId
            """)
    Optional<Payment> findByExternalTransactionIdForUpdate(
            @Param("externalTransactionId") String externalTransactionId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select payment from Payment payment where payment.paymentToken = :paymentToken")
    Optional<Payment> findByPaymentTokenForUpdate(@Param("paymentToken") UUID paymentToken);

    boolean existsByReservationIdAndStatusIn(
            Long reservationId, Collection<PaymentStatus> statuses);

    List<Payment> findAllByReservationIdOrderByCreatedAtDesc(Long reservationId);
}
