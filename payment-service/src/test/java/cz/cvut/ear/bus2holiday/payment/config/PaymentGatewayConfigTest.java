package cz.cvut.ear.bus2holiday.payment.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cz.cvut.ear.bus2holiday.payment.gateway.PaymentGateway;
import cz.cvut.ear.bus2holiday.payment.gateway.UnconfiguredPaymentGateway;
import cz.cvut.ear.bus2holiday.payment.gateway.stripe.StripePaymentGateway;
import cz.cvut.ear.bus2holiday.payment.webhook.StripeSignatureVerifier;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.time.Duration;

class PaymentGatewayConfigTest {

    private final PaymentGatewayConfig config = new PaymentGatewayConfig();

    @Test
    void noProviderMeansPaymentIsNotConfigured() {
        PaymentGateway gateway =
                config.paymentGateway(
                        new PaymentGatewayProperties(null, stripe("", "")), RestClient.builder());

        assertThat(gateway).isInstanceOf(UnconfiguredPaymentGateway.class);
        assertThat(gateway.clientConfiguration()).isEmpty();
    }

    @Test
    void stripeWithKeysExposesThePublishableKeyOnly() {
        PaymentGateway gateway =
                config.paymentGateway(
                        new PaymentGatewayProperties(
                                PaymentGatewayProperties.Provider.STRIPE,
                                stripe("sk_test_abc", "pk_test_abc")),
                        RestClient.builder());

        assertThat(gateway).isInstanceOf(StripePaymentGateway.class);
        assertThat(gateway.clientConfiguration())
                .hasValueSatisfying(
                        settings -> assertThat(settings.publishableKey()).isEqualTo("pk_test_abc"));
    }

    @Test
    void stripeWithoutASecretKeyRefusesToStart() {
        assertThatThrownBy(() -> stripeGateway("", "pk_test_abc"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("STRIPE_SECRET_KEY");
    }

    @Test
    void stripeWithoutAPublishableKeyRefusesToStart() {
        assertThatThrownBy(() -> stripeGateway("sk_test_abc", ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("STRIPE_PUBLISHABLE_KEY");
    }

    @Test
    void mixingTestAndLiveKeysRefusesToStartWithoutPrintingThem() {
        assertThatThrownBy(() -> stripeGateway("sk_live_secret", "pk_test_abc"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("both be test keys")
                .hasMessageNotContaining("sk_live_secret");
    }

    @Test
    void withoutAWebhookSecretTheWebhookIsNotConfigured() {
        StripeSignatureVerifier verifier =
                config.stripeSignatureVerifier(
                        new PaymentGatewayProperties(
                                PaymentGatewayProperties.Provider.STRIPE,
                                stripe("sk_test_abc", "pk_test_abc")));

        assertThat(verifier.configured()).isFalse();
    }

    @Test
    void aWebhookSecretConfiguresTheWebhookEvenWithoutAProvider() {
        StripeSignatureVerifier verifier =
                config.stripeSignatureVerifier(
                        new PaymentGatewayProperties(null, stripe("", "", "whsec_abc")));

        assertThat(verifier.configured()).isTrue();
    }

    @Test
    void aWebhookSecretOfTheWrongKindRefusesToStartWithoutPrintingIt() {
        assertThatThrownBy(
                        () ->
                                config.stripeSignatureVerifier(
                                        new PaymentGatewayProperties(
                                                null, stripe("", "", "sk_test_oops"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("STRIPE_WEBHOOK_SECRET")
                .hasMessageNotContaining("sk_test_oops");
    }

    private void stripeGateway(String secretKey, String publishableKey) {
        config.paymentGateway(
                new PaymentGatewayProperties(
                        PaymentGatewayProperties.Provider.STRIPE, stripe(secretKey, publishableKey)),
                RestClient.builder());
    }

    private static PaymentGatewayProperties.Stripe stripe(String secretKey, String publishableKey) {
        return stripe(secretKey, publishableKey, "");
    }

    private static PaymentGatewayProperties.Stripe stripe(
            String secretKey, String publishableKey, String webhookSecret) {
        return new PaymentGatewayProperties.Stripe(
                secretKey,
                publishableKey,
                URI.create("https://api.stripe.com"),
                "2025-03-31.basil",
                Duration.ofSeconds(2),
                Duration.ofSeconds(10),
                webhookSecret,
                Duration.ofMinutes(5));
    }
}
