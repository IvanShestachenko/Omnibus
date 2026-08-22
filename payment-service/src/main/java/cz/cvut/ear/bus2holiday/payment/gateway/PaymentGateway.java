package cz.cvut.ear.bus2holiday.payment.gateway;

import java.math.BigDecimal;
import java.util.UUID;

/** Outbound payment-provider port. No card data crosses this interface. */
public interface PaymentGateway {

    GatewayPaymentSession openSession(
            UUID idempotencyKey,
            BigDecimal amount,
            String currency,
            String paymentMethodReference);

    GatewayPaymentResult retrieve(String externalTransactionId);

    /**
     * Cancels an unfinished provider session idempotently. A successful return is authoritative:
     * the session can no longer become a successful charge. Ambiguous or already-successful
     * sessions must raise {@link PaymentGatewayException} so local state is not falsely cancelled.
     */
    void cancel(UUID idempotencyKey, String externalTransactionId);

    GatewayRefundResult refund(
            UUID idempotencyKey,
            String externalTransactionId,
            BigDecimal amount,
            String currency);
}
