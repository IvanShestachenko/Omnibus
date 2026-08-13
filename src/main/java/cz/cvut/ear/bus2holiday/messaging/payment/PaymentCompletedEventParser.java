package cz.cvut.ear.bus2holiday.messaging.payment;

import com.fasterxml.jackson.databind.JsonNode;

import cz.cvut.ear.bus2holiday.messaging.DatabaseChangeEvent;
import cz.cvut.ear.bus2holiday.messaging.DebeziumEventParser;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Component
public class PaymentCompletedEventParser {

    private static final Set<String> DATA_OPERATIONS = Set.of("c", "u", "r");
    private static final Set<String> IGNORED_STATUSES =
            Set.of("PENDING", "FAILED", "CANCELLED", "REFUNDED");

    private final DebeziumEventParser debeziumEventParser;

    public PaymentCompletedEventParser(DebeziumEventParser debeziumEventParser) {
        this.debeziumEventParser = debeziumEventParser;
    }

    public Optional<PaymentCompletedEvent> parse(byte[] value) throws IOException {
        if (value == null || value.length == 0) {
            return Optional.empty();
        }

        DatabaseChangeEvent change =
                debeziumEventParser
                        .parse(value)
                        .orElseThrow(
                                () ->
                                        new IllegalArgumentException(
                                                "Payment CDC record has no Debezium table envelope"));

        if (!"payments".equals(change.table())) {
            throw new IllegalArgumentException(
                    "Unexpected table in payment CDC topic: " + change.table());
        }
        if ("d".equals(change.operation())) {
            return Optional.empty();
        }
        if (!DATA_OPERATIONS.contains(change.operation())) {
            throw new IllegalArgumentException(
                    "Unknown payment CDC operation: " + change.operation());
        }
        if (change.after() == null || change.after().isNull()) {
            throw new IllegalArgumentException(
                    "Payment CDC data event has no after image");
        }

        JsonNode after = change.after();
        String status = requiredText(after, "status", 20);
        if (IGNORED_STATUSES.contains(status)) {
            return Optional.empty();
        }
        if (!"COMPLETED".equals(status)) {
            throw new IllegalArgumentException("Unknown payment status in CDC event: " + status);
        }

        return Optional.of(
                new PaymentCompletedEvent(
                        requiredUuid(after, "id"),
                        requiredPositiveLong(after, "reservation_id"),
                        requiredPositiveLong(after, "user_id"),
                        requiredMoney(after, "amount"),
                        requiredText(after, "currency", 3),
                        requiredText(after, "external_transaction_id", 100),
                        requiredTimestamp(after, "paid_at")));
    }

    private UUID requiredUuid(JsonNode object, String field) {
        String value = requiredText(object, field, 36);
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("Invalid payment CDC field: " + field, exception);
        }
    }

    private Long requiredPositiveLong(JsonNode object, String field) {
        JsonNode value = object.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() <= 0) {
            throw new IllegalArgumentException("Invalid payment CDC field: " + field);
        }
        return value.longValue();
    }

    private BigDecimal requiredMoney(JsonNode object, String field) {
        JsonNode value = object.path(field);
        if (!value.isTextual() && !value.isNumber()) {
            throw new IllegalArgumentException("Invalid payment CDC field: " + field);
        }

        BigDecimal amount;
        try {
            amount = new BigDecimal(value.asText());
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("Invalid payment CDC field: " + field, exception);
        }
        if (amount.signum() <= 0
                || amount.scale() > 2
                || amount.precision() - amount.scale() > 8) {
            throw new IllegalArgumentException("Invalid payment CDC field: " + field);
        }
        return amount;
    }

    private OffsetDateTime requiredTimestamp(JsonNode object, String field) {
        String value = requiredText(object, field, 64);
        try {
            return OffsetDateTime.parse(value);
        } catch (DateTimeParseException exception) {
            throw new IllegalArgumentException("Invalid payment CDC field: " + field, exception);
        }
    }

    private String requiredText(JsonNode object, String field, int maximumLength) {
        JsonNode value = object.path(field);
        if (!value.isTextual()
                || value.textValue().isBlank()
                || value.textValue().length() > maximumLength) {
            throw new IllegalArgumentException("Invalid payment CDC field: " + field);
        }
        return value.textValue();
    }
}
