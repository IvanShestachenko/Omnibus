package cz.cvut.ear.bus2holiday.payment.webhook;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Checks the {@code Stripe-Signature} header of a webhook request.
 *
 * <p>Stripe signs {@code "<timestamp>.<raw body>"} with HMAC-SHA256, keyed by the endpoint's
 * signing secret, and sends the timestamp as {@code t=} and the signature as {@code v1=}. While a
 * rolled secret is still valid there is one {@code v1} per secret, and test events carry an extra
 * {@code v0} that is ignored. The body must be the exact bytes received: re-serialised JSON does
 * not verify.
 *
 * <p>The timestamp is signed too, so refusing one outside the tolerance stops a captured request
 * from being replayed later. Stripe signs every delivery attempt afresh, so the tolerance does not
 * get in the way of its own retries. Replays inside the window are absorbed by event-ID
 * deduplication in {@link StripeWebhookService}.
 */
public final class StripeSignatureVerifier {

    public static final Duration DEFAULT_TOLERANCE = Duration.ofMinutes(5);

    private static final String SECRET_PREFIX = "whsec_";
    private static final String ALGORITHM = "HmacSHA256";

    private final String secret;
    private final long toleranceSeconds;
    private final Clock clock;

    private StripeSignatureVerifier(String secret, Duration tolerance, Clock clock) {
        this.secret = secret;
        this.toleranceSeconds = tolerance.toSeconds();
        this.clock = clock;
    }

    /**
     * A verifier for the given endpoint secret, or one that reports itself unconfigured when the
     * secret is blank.
     *
     * @throws IllegalStateException if the secret is not a webhook signing secret or the
     *     tolerance is not positive. The secret is never part of the message.
     */
    public static StripeSignatureVerifier of(String secret, Duration tolerance, Clock clock) {
        String trimmed = secret == null ? "" : secret.trim();
        if (trimmed.isEmpty()) {
            return new StripeSignatureVerifier(null, DEFAULT_TOLERANCE, clock);
        }
        if (!trimmed.startsWith(SECRET_PREFIX)) {
            throw new IllegalStateException(
                    "STRIPE_WEBHOOK_SECRET must be a webhook signing secret (whsec_...)");
        }
        if (tolerance == null || tolerance.toSeconds() <= 0) {
            throw new IllegalStateException("STRIPE_WEBHOOK_TOLERANCE must be at least 1s");
        }
        return new StripeSignatureVerifier(trimmed, tolerance, clock);
    }

    public boolean configured() {
        return secret != null;
    }

    /**
     * @throws StripeSignatureException if the header is missing or malformed, no {@code v1}
     *     signature matches the payload, or the signed timestamp is outside the tolerance
     * @throws IllegalStateException if no secret is configured
     */
    public void verify(byte[] payload, String signatureHeader) {
        if (secret == null) {
            throw new IllegalStateException("Stripe webhook signing secret is not configured");
        }
        if (signatureHeader == null || signatureHeader.isBlank()) {
            throw new StripeSignatureException(StripeSignatureException.Reason.MISSING_HEADER);
        }

        String timestamp = null;
        List<String> signatures = new ArrayList<>();
        for (String element : signatureHeader.split(",")) {
            int separator = element.indexOf('=');
            if (separator <= 0) {
                continue;
            }
            String key = element.substring(0, separator).trim();
            String value = element.substring(separator + 1).trim();
            if ("t".equals(key) && timestamp == null) {
                timestamp = value;
            } else if ("v1".equals(key) && !value.isEmpty()) {
                signatures.add(value);
            }
        }
        long signedAt = parseTimestamp(timestamp);
        if (signatures.isEmpty()) {
            throw new StripeSignatureException(StripeSignatureException.Reason.MALFORMED_HEADER);
        }

        byte[] expected = expectedSignature(timestamp, payload == null ? new byte[0] : payload);
        boolean matched = false;
        for (String signature : signatures) {
            // Constant-time, so response timing does not reveal how much of a guess was right.
            matched |=
                    MessageDigest.isEqual(
                            expected, signature.getBytes(StandardCharsets.US_ASCII));
        }
        if (!matched) {
            throw new StripeSignatureException(
                    StripeSignatureException.Reason.NO_MATCHING_SIGNATURE);
        }

        // Checked after the signature, so a stale but genuine delivery is told apart from a
        // forged one in the logs.
        long now = clock.instant().getEpochSecond();
        if (Math.abs(now - signedAt) > toleranceSeconds) {
            throw new StripeSignatureException(
                    StripeSignatureException.Reason.TIMESTAMP_OUTSIDE_TOLERANCE);
        }
    }

    private static long parseTimestamp(String timestamp) {
        if (timestamp == null || timestamp.isEmpty() || timestamp.length() > 12) {
            throw new StripeSignatureException(StripeSignatureException.Reason.MALFORMED_HEADER);
        }
        for (int i = 0; i < timestamp.length(); i++) {
            char digit = timestamp.charAt(i);
            if (digit < '0' || digit > '9') {
                throw new StripeSignatureException(
                        StripeSignatureException.Reason.MALFORMED_HEADER);
            }
        }
        return Long.parseLong(timestamp);
    }

    private byte[] expectedSignature(String timestamp, byte[] payload) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), ALGORITHM));
            mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
            mac.update(payload);
            return HexFormat.of()
                    .formatHex(mac.doFinal())
                    .getBytes(StandardCharsets.US_ASCII);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("HmacSHA256 is unavailable", exception);
        }
    }

    @Override
    public String toString() {
        return "StripeSignatureVerifier[configured=" + configured()
                + ", toleranceSeconds=" + toleranceSeconds + "]";
    }
}
