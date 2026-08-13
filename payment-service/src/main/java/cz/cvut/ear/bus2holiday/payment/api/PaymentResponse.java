package cz.cvut.ear.bus2holiday.payment.api;

import cz.cvut.ear.bus2holiday.payment.application.PaymentSnapshot;
import cz.cvut.ear.bus2holiday.payment.domain.PaymentStatus;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

public record PaymentResponse(
        UUID paymentToken,
        Long reservationId,
        BigDecimal amount,
        String currency,
        PaymentStatus status,
        NextAction nextAction,
        OffsetDateTime createdAt,
        OffsetDateTime paidAt) {

    public enum NextAction {
        CONFIRM_PAYMENT,
        NONE
    }

    static PaymentResponse from(PaymentSnapshot payment) {
        NextAction nextAction =
                payment.status() == PaymentStatus.PENDING
                        ? NextAction.CONFIRM_PAYMENT
                        : NextAction.NONE;
        return new PaymentResponse(
                payment.paymentToken(),
                payment.reservationId(),
                payment.amount(),
                payment.currency(),
                payment.status(),
                nextAction,
                payment.createdAt(),
                payment.paidAt());
    }
}
