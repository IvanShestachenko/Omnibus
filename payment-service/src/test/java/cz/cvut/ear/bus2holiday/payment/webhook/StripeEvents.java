package cz.cvut.ear.bus2holiday.payment.webhook;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Snapshot events shaped like the ones Stripe sends, and their signatures. */
public final class StripeEvents {

    private StripeEvents() {}

    public static String paymentIntentEvent(
            String eventId, String type, String status, long amount, UUID paymentToken) {
        String metadata =
                paymentToken == null ? "{}" : "{\"payment_token\": \"" + paymentToken + "\"}";
        return """
                {
                  "id": "%s",
                  "object": "event",
                  "api_version": "2025-03-31.basil",
                  "created": 1700000000,
                  "livemode": false,
                  "type": "%s",
                  "data": {
                    "object": {
                      "id": "pi_3Q0abc",
                      "object": "payment_intent",
                      "amount": %d,
                      "currency": "eur",
                      "status": "%s",
                      "metadata": %s
                    }
                  }
                }
                """
                .formatted(eventId, type, amount, status, metadata);
    }

    public static String signatureHeader(String secret, long timestamp, byte[] payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
            return "t=" + timestamp + ",v1=" + HexFormat.of().formatHex(mac.doFinal(payload));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
