package cz.cvut.ear.bus2holiday.payment.gateway.stripe;

import java.net.URI;
import java.time.Duration;

/**
 * Stripe settings after validation. Built only when Stripe is the selected provider, so a
 * deployment without keys starts normally and simply reports payment as not configured.
 */
public record StripeSettings(
        String secretKey,
        String publishableKey,
        URI apiBase,
        String apiVersion,
        Duration connectTimeout,
        Duration readTimeout) {

    /**
     * @throws IllegalStateException naming the missing or inconsistent setting. Key values are
     *     never part of the message.
     */
    public static StripeSettings validated(
            String secretKey,
            String publishableKey,
            URI apiBase,
            String apiVersion,
            Duration connectTimeout,
            Duration readTimeout) {
        String secret = trimmed(secretKey);
        String publishable = trimmed(publishableKey);
        if (!secret.startsWith("sk_") && !secret.startsWith("rk_")) {
            throw new IllegalStateException(
                    "PAYMENT_GATEWAY_PROVIDER=stripe needs STRIPE_SECRET_KEY (sk_... or rk_...)");
        }
        if (!publishable.startsWith("pk_")) {
            throw new IllegalStateException(
                    "PAYMENT_GATEWAY_PROVIDER=stripe needs STRIPE_PUBLISHABLE_KEY (pk_...)");
        }
        if (isTestKey(secret) != isTestKey(publishable)) {
            throw new IllegalStateException(
                    "STRIPE_SECRET_KEY and STRIPE_PUBLISHABLE_KEY must both be test keys or both"
                            + " live keys");
        }
        if (apiBase == null || !"https".equals(apiBase.getScheme())) {
            throw new IllegalStateException("STRIPE_API_BASE must be an HTTPS URL");
        }
        if (trimmed(apiVersion).isEmpty()) {
            throw new IllegalStateException("STRIPE_API_VERSION must not be blank");
        }
        requirePositive(connectTimeout, "Stripe connect timeout");
        requirePositive(readTimeout, "Stripe read timeout");
        return new StripeSettings(
                secret, publishable, apiBase, apiVersion.trim(), connectTimeout, readTimeout);
    }

    public boolean testMode() {
        return isTestKey(secretKey);
    }

    private static boolean isTestKey(String key) {
        return key.startsWith("sk_test_") || key.startsWith("rk_test_") || key.startsWith("pk_test_");
    }

    private static String trimmed(String value) {
        return value == null ? "" : value.trim();
    }

    private static void requirePositive(Duration duration, String name) {
        if (duration == null || duration.isZero() || duration.isNegative()) {
            throw new IllegalStateException(name + " must be positive");
        }
    }

    @Override
    public String toString() {
        // Records print every component by default, and this one holds the secret key.
        return "StripeSettings[apiBase=" + apiBase + ", apiVersion=" + apiVersion
                + ", testMode=" + testMode() + "]";
    }
}
