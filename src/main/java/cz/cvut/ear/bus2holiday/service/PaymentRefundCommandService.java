package cz.cvut.ear.bus2holiday.service;

import cz.cvut.ear.bus2holiday.dao.PaymentCompletionReceiptRepository;
import cz.cvut.ear.bus2holiday.dao.PaymentRefundCommandRepository;
import cz.cvut.ear.bus2holiday.model.PaymentCompletionReceipt;
import cz.cvut.ear.bus2holiday.model.PaymentRefundCommand;
import cz.cvut.ear.bus2holiday.model.enums.PaymentCompletionOutcome;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PaymentRefundCommandService {

    static final String CANCELLATION_REASON = "reservation_cancelled_after_settlement";

    private final PaymentCompletionReceiptRepository receiptRepository;
    private final PaymentRefundCommandRepository commandRepository;

    public PaymentRefundCommandService(
            PaymentCompletionReceiptRepository receiptRepository,
            PaymentRefundCommandRepository commandRepository) {
        this.receiptRepository = receiptRepository;
        this.commandRepository = commandRepository;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueueRefundRequired(PaymentCompletionReceipt receipt) {
        if (receipt.getOutcome() != PaymentCompletionOutcome.REFUND_REQUIRED) {
            throw new IllegalArgumentException(
                    "Only a refund-required receipt can create this command");
        }
        enqueue(receipt, receipt.getReason());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueueAfterCancellation(Long reservationId) {
        receiptRepository
                .findByReservationIdAndOutcome(
                        reservationId, PaymentCompletionOutcome.CONFIRMED)
                .ifPresent(receipt -> enqueue(receipt, CANCELLATION_REASON));
    }

    private void enqueue(PaymentCompletionReceipt receipt, String reason) {
        if (reason == null || reason.isBlank() || reason.length() > 64) {
            throw new IllegalArgumentException("Refund command reason must contain 1-64 characters");
        }

        PaymentRefundCommand existing =
                commandRepository.findById(receipt.getPaymentId()).orElse(null);
        if (existing == null) {
            commandRepository.save(PaymentRefundCommand.from(receipt, reason));
            return;
        }
        if (!existing.matches(receipt)) {
            throw new IllegalStateException(
                    "Refund command identity conflict for payment " + receipt.getPaymentId());
        }
    }
}
