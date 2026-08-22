package cz.cvut.ear.bus2holiday.payment.refund;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

public record PaymentRefundCommand(
        UUID paymentId,
        Long reservationId,
        Long userId,
        BigDecimal amount,
        String currency,
        String externalTransactionId,
        OffsetDateTime paidAt,
        String reason,
        OffsetDateTime requestedAt) {}
