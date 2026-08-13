package cz.cvut.ear.bus2holiday.dao;

import cz.cvut.ear.bus2holiday.model.PaymentCompletionReceipt;
import cz.cvut.ear.bus2holiday.model.enums.PaymentCompletionOutcome;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface PaymentCompletionReceiptRepository
        extends JpaRepository<PaymentCompletionReceipt, UUID> {

    boolean existsByReservationIdAndOutcome(
            Long reservationId, PaymentCompletionOutcome outcome);

    Optional<PaymentCompletionReceipt> findByReservationIdAndOutcome(
            Long reservationId, PaymentCompletionOutcome outcome);
}
