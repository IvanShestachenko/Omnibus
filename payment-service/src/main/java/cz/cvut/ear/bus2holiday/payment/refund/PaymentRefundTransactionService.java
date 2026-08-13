package cz.cvut.ear.bus2holiday.payment.refund;

import cz.cvut.ear.bus2holiday.payment.domain.Payment;
import cz.cvut.ear.bus2holiday.payment.domain.PaymentStatus;
import cz.cvut.ear.bus2holiday.payment.persistence.PaymentRepository;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
public class PaymentRefundTransactionService {

    private final PaymentRepository paymentRepository;

    public PaymentRefundTransactionService(PaymentRepository paymentRepository) {
        this.paymentRepository = paymentRepository;
    }

    @Transactional(readOnly = true)
    public RefundablePayment load(UUID paymentId) {
        Payment payment =
                paymentRepository
                        .findById(paymentId)
                        .orElseThrow(() -> new PaymentRefundException("Refund payment not found"));
        return snapshot(payment);
    }

    @Transactional
    public boolean recordRefund(PaymentRefundCommand command, String externalRefundId) {
        Payment payment =
                paymentRepository
                        .findByIdForUpdate(command.paymentId())
                        .orElseThrow(() -> new PaymentRefundException("Refund payment not found"));
        validateFacts(payment, command);

        if (payment.getStatus() == PaymentStatus.REFUNDED) {
            if (!externalRefundId.equals(payment.getRefundTransactionId())) {
                throw new PaymentRefundException("Refund replay returned a different transaction ID");
            }
            return false;
        }
        if (payment.getStatus() != PaymentStatus.COMPLETED) {
            throw new PaymentRefundException(
                    "Only completed payments can be refunded; current status is "
                            + payment.getStatus());
        }

        payment.refund(externalRefundId);
        return true;
    }

    static void validateFacts(Payment payment, PaymentRefundCommand command) {
        if (!payment.getId().equals(command.paymentId())
                || !payment.getReservationId().equals(command.reservationId())
                || !payment.getUserId().equals(command.userId())
                || payment.getAmount().compareTo(command.amount()) != 0
                || !payment.getCurrency().equals(command.currency())
                || !command.externalTransactionId().equals(payment.getExternalTransactionId())
                || payment.getPaidAt() == null
                || !payment.getPaidAt().isEqual(command.paidAt())) {
            throw new PaymentRefundException("Refund command does not match immutable payment facts");
        }
    }

    private RefundablePayment snapshot(Payment payment) {
        return new RefundablePayment(
                payment.getId(),
                payment.getReservationId(),
                payment.getUserId(),
                payment.getAmount(),
                payment.getCurrency(),
                payment.getStatus(),
                payment.getExternalTransactionId(),
                payment.getPaidAt(),
                payment.getRefundTransactionId());
    }
}
