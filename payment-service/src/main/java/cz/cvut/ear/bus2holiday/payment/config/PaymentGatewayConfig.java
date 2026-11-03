package cz.cvut.ear.bus2holiday.payment.config;

import cz.cvut.ear.bus2holiday.payment.gateway.PaymentGateway;
import cz.cvut.ear.bus2holiday.payment.gateway.UnconfiguredPaymentGateway;
import cz.cvut.ear.bus2holiday.payment.gateway.stripe.StripePaymentGateway;
import cz.cvut.ear.bus2holiday.payment.gateway.stripe.StripeSettings;
import cz.cvut.ear.bus2holiday.payment.webhook.StripeSignatureVerifier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Clock;

@Configuration(proxyBeanMethods = false)
public class PaymentGatewayConfig {

    private static final Logger LOG = LoggerFactory.getLogger(PaymentGatewayConfig.class);

    @Bean
    PaymentGateway paymentGateway(
            PaymentGatewayProperties properties, RestClient.Builder restClientBuilder) {
        return switch (properties.provider()) {
            case NONE -> {
                LOG.warn(
                        "No payment provider is configured (PAYMENT_GATEWAY_PROVIDER=none)."
                                + " Payment requests are refused with PAYMENT_NOT_CONFIGURED.");
                yield new UnconfiguredPaymentGateway();
            }
            case STRIPE -> stripe(properties.stripe(), restClientBuilder);
        };
    }

    /**
     * Built whatever the provider, so an intent opened before a switch to {@code none} can still
     * report its outcome. Without a secret the webhook endpoint refuses every request.
     */
    @Bean
    StripeSignatureVerifier stripeSignatureVerifier(PaymentGatewayProperties properties) {
        PaymentGatewayProperties.Stripe stripe = properties.stripe();
        StripeSignatureVerifier verifier =
                StripeSignatureVerifier.of(
                        stripe == null ? null : stripe.webhookSecret(),
                        stripe == null || stripe.webhookTolerance() == null
                                ? StripeSignatureVerifier.DEFAULT_TOLERANCE
                                : stripe.webhookTolerance(),
                        Clock.systemUTC());
        if (!verifier.configured()
                && properties.provider() == PaymentGatewayProperties.Provider.STRIPE) {
            LOG.warn(
                    "STRIPE_WEBHOOK_SECRET is not set. A payment is recorded only when the"
                            + " browser returns to /api/payments/confirm.");
        }
        return verifier;
    }

    static StripePaymentGateway stripe(
            PaymentGatewayProperties.Stripe stripe, RestClient.Builder restClientBuilder) {
        if (stripe == null) {
            throw new IllegalStateException("payment.gateway.stripe settings are missing");
        }
        StripeSettings settings =
                StripeSettings.validated(
                        stripe.secretKey(),
                        stripe.publishableKey(),
                        stripe.apiBase(),
                        stripe.apiVersion(),
                        stripe.connectTimeout(),
                        stripe.readTimeout());

        HttpClient httpClient =
                HttpClient.newBuilder()
                        .connectTimeout(settings.connectTimeout())
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(settings.readTimeout());

        LOG.info(
                "Payments use Stripe in {} mode (API version {})",
                settings.testMode() ? "test" : "live",
                settings.apiVersion());
        return new StripePaymentGateway(
                StripePaymentGateway.client(
                        restClientBuilder.requestFactory(requestFactory), settings),
                settings.publishableKey());
    }
}
