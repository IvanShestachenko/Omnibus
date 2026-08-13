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

    GatewayRefundResult refund(
            UUID idempotencyKey,
            String externalTransactionId,
            BigDecimal amount,
            String currency);
}
