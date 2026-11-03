package cz.cvut.ear.bus2holiday.payment.gateway;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

/**
 * Stands in for a provider when none is configured. Every operation fails as {@code
 * NOT_CONFIGURED}, so a deployment without provider keys can never report a payment as
 * successful.
 */
public final class UnconfiguredPaymentGateway implements PaymentGateway {

    @Override
    public Optional<GatewayClientConfiguration> clientConfiguration() {
        return Optional.empty();
    }

    @Override
    public GatewayPaymentSession openSession(
            UUID idempotencyKey,
            BigDecimal amount,
            String currency,
            String paymentMethodReference) {
        throw notConfigured();
    }

    @Override
    public GatewayPaymentResult retrieve(String externalTransactionId) {
        throw notConfigured();
    }

    @Override
    public Optional<String> clientSecret(String externalTransactionId) {
        throw notConfigured();
    }

    @Override
    public void cancel(UUID idempotencyKey, String externalTransactionId) {
        throw notConfigured();
    }

    @Override
    public GatewayRefundResult refund(
            UUID idempotencyKey,
            String externalTransactionId,
            BigDecimal amount,
            String currency) {
        throw notConfigured();
    }

    private static PaymentGatewayException notConfigured() {
        return new PaymentGatewayException(PaymentGatewayException.Reason.NOT_CONFIGURED);
    }
}
