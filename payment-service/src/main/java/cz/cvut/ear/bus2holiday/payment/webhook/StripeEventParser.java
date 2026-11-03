package cz.cvut.ear.bus2holiday.payment.webhook;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import cz.cvut.ear.bus2holiday.payment.gateway.GatewayPaymentState;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Reads a Stripe snapshot event (the {@code Event} object with {@code data.object}). Only call it
 * on a body whose signature has been verified.
 *
 * <p>The event type, not the intent's status, decides the outcome, mirroring how
 * {@code StripePaymentGateway} maps statuses: {@code succeeded} completes, a failed attempt
 * declines, {@code canceled} cancels. {@code payment_intent.created} changes no status. It is
 * handled for the intent whose ID this service lost to a crash: the browser never received that
 * intent's client secret, so it is never confirmed, and creation is the only event Stripe ever
 * sends for it.
 */
@Component
public class StripeEventParser {

    private static final Map<String, GatewayPaymentState> HANDLED_TYPES =
            Map.of(
                    "payment_intent.created", GatewayPaymentState.REQUIRES_ACTION,
                    "payment_intent.succeeded", GatewayPaymentState.SUCCEEDED,
                    "payment_intent.payment_failed", GatewayPaymentState.DECLINED,
                    "payment_intent.canceled", GatewayPaymentState.CANCELLED);

    private static final Pattern EVENT_ID = Pattern.compile("evt_[A-Za-z0-9_]{1,251}");
    private static final Pattern PAYMENT_INTENT_ID = Pattern.compile("pi_[A-Za-z0-9]{1,96}");
    private static final Pattern CURRENCY = Pattern.compile("[a-z]{3}");

    private final ObjectMapper objectMapper;

    public StripeEventParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * @return the event, or empty when its type is not one this service acts on
     * @throws IOException if the body is not JSON
     * @throws IllegalArgumentException if a handled event lacks a field it needs
     */
    public Optional<PaymentIntentEvent> parse(byte[] payload) throws IOException {
        JsonNode root = objectMapper.readTree(payload == null ? new byte[0] : payload);
        if (root == null || !root.isObject() || !"event".equals(text(root, "object"))) {
            throw new IllegalArgumentException("Body is not a Stripe event");
        }
        String eventId = text(root, "id");
        if (eventId == null || !EVENT_ID.matcher(eventId).matches()) {
            throw new IllegalArgumentException("Stripe event has no valid ID");
        }
        String type = text(root, "type");
        if (type == null || type.isBlank()) {
            throw new IllegalArgumentException("Stripe event has no type");
        }
        GatewayPaymentState state = HANDLED_TYPES.get(type);
        if (state == null) {
            return Optional.empty();
        }

        JsonNode intent = root.path("data").path("object");
        if (!intent.isObject() || !"payment_intent".equals(text(intent, "object"))) {
            throw new IllegalArgumentException(type + " does not carry a PaymentIntent");
        }
        String intentId = text(intent, "id");
        if (intentId == null || !PAYMENT_INTENT_ID.matcher(intentId).matches()) {
            throw new IllegalArgumentException(type + " has no valid PaymentIntent ID");
        }
        if (state == GatewayPaymentState.SUCCEEDED && !"succeeded".equals(text(intent, "status"))) {
            // A payment is only ever completed on Stripe's own succeeded status.
            throw new IllegalArgumentException(
                    type + " carries a PaymentIntent that has not succeeded");
        }
        JsonNode amount = intent.path("amount");
        if (!amount.isIntegralNumber() || !amount.canConvertToLong() || amount.longValue() <= 0) {
            throw new IllegalArgumentException(type + " has no valid amount");
        }
        String currency = text(intent, "currency");
        if (currency == null || !CURRENCY.matcher(currency).matches()) {
            throw new IllegalArgumentException(type + " has no valid currency");
        }

        return Optional.of(
                new PaymentIntentEvent(
                        eventId,
                        type,
                        intentId,
                        paymentToken(intent.path("metadata")),
                        BigDecimal.valueOf(amount.longValue(), 2),
                        currency.toUpperCase(Locale.ROOT),
                        state));
    }

    private static UUID paymentToken(JsonNode metadata) {
        String token = text(metadata, "payment_token");
        if (token == null) {
            return null;
        }
        try {
            return UUID.fromString(token);
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private static String text(JsonNode object, String field) {
        JsonNode value = object.path(field);
        return value.isTextual() ? value.textValue() : null;
    }
}
