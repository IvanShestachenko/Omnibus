package cz.cvut.ear.bus2holiday.payment.gateway.mock;

import cz.cvut.ear.bus2holiday.payment.gateway.GatewayPaymentResult;
import cz.cvut.ear.bus2holiday.payment.gateway.GatewayPaymentSession;
import cz.cvut.ear.bus2holiday.payment.gateway.GatewayPaymentState;
import cz.cvut.ear.bus2holiday.payment.gateway.GatewayRefundResult;
import cz.cvut.ear.bus2holiday.payment.gateway.PaymentGateway;
import cz.cvut.ear.bus2holiday.payment.gateway.PaymentGatewayException;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Stateless teaching adapter. The scenario is encoded in a server-created transaction ID so a
 * retry or another pod observes the same result without sharing process memory.
 */
@Component
@ConditionalOnProperty(
        name = "payment.gateway.provider",
        havingValue = "mock",
        matchIfMissing = true)
public class MockPaymentGateway implements PaymentGateway {

    public static final String SUCCESS_METHOD = "pm_mock_success";
    public static final String DECLINE_METHOD = "pm_mock_decline";
    public static final String TIMEOUT_METHOD = "pm_mock_timeout";

    private static final String SUCCESS_PREFIX = "mock_pi_success_";
    private static final String DECLINE_PREFIX = "mock_pi_decline_";
    private static final String TIMEOUT_PREFIX = "mock_pi_timeout_";
    private static final String REFUND_PREFIX = "mock_re_";
    private static final long TIMEOUT_DELAY_MILLIS = 1_500L;

    @Override
    public GatewayPaymentSession openSession(
            UUID idempotencyKey,
            BigDecimal amount,
            String currency,
            String paymentMethodReference) {
        String prefix =
                switch (paymentMethodReference) {
                    case SUCCESS_METHOD -> SUCCESS_PREFIX;
                    case DECLINE_METHOD -> DECLINE_PREFIX;
                    case TIMEOUT_METHOD -> {
                        simulateSlowProvider();
                        yield TIMEOUT_PREFIX;
                    }
                    default ->
                            throw new PaymentGatewayException(
                                    PaymentGatewayException.Reason.INVALID_PAYMENT_METHOD);
                };
        return new GatewayPaymentSession(
                prefix + idempotencyKey,
                GatewayPaymentState.REQUIRES_ACTION);
    }

    @Override
    public GatewayPaymentResult retrieve(String externalTransactionId) {
        if (isSuccessfulSession(externalTransactionId)) {
            return new GatewayPaymentResult(GatewayPaymentState.SUCCEEDED);
        }
        if (externalTransactionId != null && externalTransactionId.startsWith(DECLINE_PREFIX)) {
            return new GatewayPaymentResult(GatewayPaymentState.DECLINED);
        }
        throw new PaymentGatewayException(PaymentGatewayException.Reason.INVALID_SESSION);
    }

    @Override
    public void cancel(UUID idempotencyKey, String externalTransactionId) {
        if (idempotencyKey == null
                || externalTransactionId == null
                || !externalTransactionId.startsWith(DECLINE_PREFIX)) {
            throw new PaymentGatewayException(PaymentGatewayException.Reason.INVALID_SESSION);
        }
    }

    @Override
    public GatewayRefundResult refund(
            UUID idempotencyKey,
            String externalTransactionId,
            BigDecimal amount,
            String currency) {
        if (idempotencyKey == null
                || externalTransactionId == null
                || !isSuccessfulSession(externalTransactionId)
                || amount == null
                || amount.signum() <= 0
                || !"EUR".equals(currency)) {
            throw new PaymentGatewayException(PaymentGatewayException.Reason.INVALID_SESSION);
        }
        return new GatewayRefundResult(REFUND_PREFIX + idempotencyKey);
    }

    private boolean isSuccessfulSession(String externalTransactionId) {
        return externalTransactionId != null
                && (externalTransactionId.startsWith(SUCCESS_PREFIX)
                        || externalTransactionId.startsWith(TIMEOUT_PREFIX));
    }

    private void simulateSlowProvider() {
        try {
            Thread.sleep(TIMEOUT_DELAY_MILLIS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new PaymentGatewayException(PaymentGatewayException.Reason.UNAVAILABLE);
        }
    }
}
