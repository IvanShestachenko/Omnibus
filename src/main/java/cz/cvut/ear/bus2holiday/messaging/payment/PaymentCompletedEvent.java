package cz.cvut.ear.bus2holiday.messaging.payment;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

/** The payment fields Core needs to apply a completed-payment fact without a callback. */
public record PaymentCompletedEvent(
        UUID paymentId,
        Long reservationId,
        Long userId,
        BigDecimal amount,
        String currency,
        String externalTransactionId,
        OffsetDateTime paidAt) {}
