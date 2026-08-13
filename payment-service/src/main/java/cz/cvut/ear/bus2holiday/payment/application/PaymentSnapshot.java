package cz.cvut.ear.bus2holiday.payment.application;

import cz.cvut.ear.bus2holiday.payment.domain.Payment;
import cz.cvut.ear.bus2holiday.payment.domain.PaymentStatus;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

public record PaymentSnapshot(
        UUID paymentToken,
        Long reservationId,
        Long userId,
        BigDecimal amount,
        String currency,
        PaymentStatus status,
        String paymentMethodId,
        String externalTransactionId,
        OffsetDateTime createdAt,
        OffsetDateTime paidAt) {

    static PaymentSnapshot from(Payment payment) {
        return new PaymentSnapshot(
                payment.getPaymentToken(),
                payment.getReservationId(),
                payment.getUserId(),
                payment.getAmount(),
                payment.getCurrency(),
                payment.getStatus(),
                payment.getPaymentMethodId(),
                payment.getExternalTransactionId(),
                payment.getCreatedAt(),
                payment.getPaidAt());
    }
}
