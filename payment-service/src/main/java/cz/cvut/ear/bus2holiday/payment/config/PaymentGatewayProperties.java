package cz.cvut.ear.bus2holiday.payment.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;
import java.time.Duration;

/**
 * Which payment provider this deployment uses. {@code NONE} is the default: the service starts,
 * and every payment request is refused as not configured instead of pretending to charge.
 */
@ConfigurationProperties("payment.gateway")
public record PaymentGatewayProperties(Provider provider, Stripe stripe) {

    public enum Provider {
        NONE,
        STRIPE
    }

    public PaymentGatewayProperties {
        provider = provider == null ? Provider.NONE : provider;
    }

    /**
     * @param webhookSecret the signing secret of the registered webhook endpoint; blank leaves
     *     the webhook endpoint refusing every request
     * @param webhookTolerance how far a signed webhook timestamp may be from this clock
     */
    public record Stripe(
            String secretKey,
            String publishableKey,
            URI apiBase,
            String apiVersion,
            Duration connectTimeout,
            Duration readTimeout,
            String webhookSecret,
            Duration webhookTolerance) {

        @Override
        public String toString() {
            return "Stripe[apiBase=" + apiBase + ", apiVersion=" + apiVersion + "]";
        }
    }
}
