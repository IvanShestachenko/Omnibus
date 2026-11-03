package cz.cvut.ear.bus2holiday.payment.gateway;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

/** Outbound payment-provider port. No card data crosses this interface. */
public interface PaymentGateway {

    /**
     * What the browser needs to collect a payment method with this provider, or empty when no
     * provider is configured. Empty means every other method fails with {@code NOT_CONFIGURED}.
     */
    Optional<GatewayClientConfiguration> clientConfiguration();

    GatewayPaymentSession openSession(
            UUID idempotencyKey,
            BigDecimal amount,
            String currency,
            String paymentMethodReference);

    GatewayPaymentResult retrieve(String externalTransactionId);

    /**
     * The secret the customer's browser uses to confirm an open session with the provider, which
     * is where Strong Customer Authentication happens. Empty when the provider confirms sessions
     * without the browser. It must only be returned to the payment's owner.
     */
    Optional<String> clientSecret(String externalTransactionId);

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
