package cz.cvut.ear.bus2holiday.payment.persistence;

import cz.cvut.ear.bus2holiday.payment.domain.Payment;
import cz.cvut.ear.bus2holiday.payment.domain.PaymentStatus;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PaymentRepository extends JpaRepository<Payment, UUID> {

    Optional<Payment> findByPaymentTokenAndUserId(UUID paymentToken, Long userId);

    boolean existsByReservationIdAndStatusIn(
            Long reservationId, Collection<PaymentStatus> statuses);

    List<Payment> findAllByReservationIdOrderByCreatedAtDesc(Long reservationId);
}
