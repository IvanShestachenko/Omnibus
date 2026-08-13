package cz.cvut.ear.bus2holiday.payment.refund;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Component
public class PaymentRefundCommandParser {

    private static final String EXPECTED_SCHEMA = "public";
    private static final String EXPECTED_TABLE = "payment_refund_command";
    private static final Set<String> DATA_OPERATIONS = Set.of("c", "r", "u");

    private final ObjectMapper objectMapper;

    public PaymentRefundCommandParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public Optional<PaymentRefundCommand> parse(byte[] value) throws IOException {
        if (value == null || value.length == 0) {
            return Optional.empty();
        }

        JsonNode root = objectMapper.readTree(value);
        JsonNode payload = root.has("payload") ? root.path("payload") : root;
        JsonNode source = payload.path("source");
        String schema = optionalText(source.path("schema"));
        String table = optionalText(source.path("table"));
        String operation = optionalText(payload.path("op"));

        if (schema == null || table == null || operation == null) {
            throw invalidEnvelope("missing source schema, table, or operation");
        }
        if (!EXPECTED_SCHEMA.equals(schema) || !EXPECTED_TABLE.equals(table)) {
            throw invalidEnvelope("unexpected source " + schema + "." + table);
        }
        if ("d".equals(operation)) {
            return Optional.empty();
        }
        if (!DATA_OPERATIONS.contains(operation)) {
            throw invalidEnvelope("unknown operation " + operation);
        }

        JsonNode after = payload.path("after");
        if (!after.isObject()) {
            throw invalidEnvelope("data operation has no after image");
        }

        return Optional.of(
                new PaymentRefundCommand(
                        requiredUuid(after, "payment_id"),
                        requiredPositiveLong(after, "reservation_id"),
                        requiredPositiveLong(after, "user_id"),
                        requiredMoney(after, "amount"),
                        requiredText(after, "currency", 3),
                        requiredText(after, "external_transaction_id", 100),
                        requiredTimestamp(after, "paid_at"),
                        requiredText(after, "reason", 64),
                        requiredTimestamp(after, "requested_at")));
    }

    private UUID requiredUuid(JsonNode object, String field) {
        try {
            return UUID.fromString(requiredText(object, field, 36));
        } catch (IllegalArgumentException exception) {
            throw invalidField(field, exception);
        }
    }

    private Long requiredPositiveLong(JsonNode object, String field) {
        JsonNode value = object.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() <= 0) {
            throw invalidField(field, null);
        }
        return value.longValue();
    }

    private BigDecimal requiredMoney(JsonNode object, String field) {
        JsonNode value = object.path(field);
        if (!value.isTextual() && !value.isNumber()) {
            throw invalidField(field, null);
        }

        try {
            BigDecimal amount = new BigDecimal(value.asText());
            if (amount.signum() <= 0
                    || amount.scale() > 2
                    || amount.precision() - amount.scale() > 8) {
                throw invalidField(field, null);
            }
            return amount;
        } catch (NumberFormatException exception) {
            throw invalidField(field, exception);
        }
    }

    private OffsetDateTime requiredTimestamp(JsonNode object, String field) {
        String text = requiredText(object, field, 64);
        try {
            return OffsetDateTime.parse(text);
        } catch (DateTimeParseException exception) {
            throw invalidField(field, exception);
        }
    }

    private String requiredText(JsonNode object, String field, int maximumLength) {
        JsonNode value = object.path(field);
        if (!value.isTextual()
                || value.textValue().isBlank()
                || value.textValue().length() > maximumLength) {
            throw invalidField(field, null);
        }
        return value.textValue();
    }

    private String optionalText(JsonNode node) {
        return node.isTextual() && !node.textValue().isBlank() ? node.textValue() : null;
    }

    private IllegalArgumentException invalidEnvelope(String reason) {
        return new IllegalArgumentException("Invalid refund command CDC envelope: " + reason);
    }

    private IllegalArgumentException invalidField(String field, Exception cause) {
        return new IllegalArgumentException("Invalid refund command CDC field: " + field, cause);
    }
}
