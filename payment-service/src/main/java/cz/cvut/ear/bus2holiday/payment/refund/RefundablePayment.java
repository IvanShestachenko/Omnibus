package cz.cvut.ear.bus2holiday.payment.refund;

import cz.cvut.ear.bus2holiday.payment.domain.PaymentStatus;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

record RefundablePayment(
        UUID paymentId,
        Long reservationId,
        Long userId,
        BigDecimal amount,
        String currency,
        PaymentStatus status,
        String externalTransactionId,
        OffsetDateTime paidAt,
        String refundTransactionId) {}
