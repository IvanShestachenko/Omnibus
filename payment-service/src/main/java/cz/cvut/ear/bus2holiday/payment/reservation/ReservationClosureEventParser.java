package cz.cvut.ear.bus2holiday.payment.reservation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import cz.cvut.ear.bus2holiday.payment.core.ReservationStatus;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Optional;
import java.util.Set;

@Component
public class ReservationClosureEventParser {

    private static final Set<String> DATA_OPERATIONS = Set.of("c", "r", "u");
    private static final Set<String> CLOSURE_STATUSES = Set.of("TIMED_OUT", "CANCELLED");

    private final ObjectMapper objectMapper;

    public ReservationClosureEventParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public Optional<ReservationClosureEvent> parse(byte[] value) throws IOException {
        if (value == null || value.length == 0) {
            return Optional.empty();
        }

        JsonNode root = objectMapper.readTree(value);
        JsonNode payload = root.has("payload") ? root.path("payload") : root;
        JsonNode source = payload.path("source");
        String schema = optionalText(source.path("schema"));
        String table = optionalText(source.path("table"));
        String operation = optionalText(payload.path("op"));

        if (!"public".equals(schema) || !"reservation".equals(table)) {
            throw new IllegalArgumentException(
                    "Unexpected source in reservation lifecycle topic: "
                            + schema + "." + table);
        }
        if ("d".equals(operation)) {
            return Optional.empty();
        }
        if (!DATA_OPERATIONS.contains(operation)) {
            throw new IllegalArgumentException(
                    "Unknown reservation CDC operation: " + operation);
        }

        JsonNode after = payload.path("after");
        if (!after.isObject()) {
            throw new IllegalArgumentException("Reservation CDC event has no after image");
        }

        String statusText = requiredText(after, "status", 20);
        if (!CLOSURE_STATUSES.contains(statusText)) {
            // Payment Service owns only reservation-closing transitions. New unrelated Core
            // statuses must not become poison records for this single-partition CDC topic.
            return Optional.empty();
        }

        return Optional.of(
                new ReservationClosureEvent(
                        requiredPositiveLong(after, "id"),
                        ReservationStatus.valueOf(statusText),
                        requiredTimestamp(after, "updated_at")));
    }

    private Long requiredPositiveLong(JsonNode object, String field) {
        JsonNode value = object.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() <= 0) {
            throw new IllegalArgumentException("Invalid reservation CDC field: " + field);
        }
        return value.longValue();
    }

    private String requiredText(JsonNode object, String field, int maximumLength) {
        JsonNode value = object.path(field);
        if (!value.isTextual()
                || value.textValue().isBlank()
                || value.textValue().length() > maximumLength) {
            throw new IllegalArgumentException("Invalid reservation CDC field: " + field);
        }
        return value.textValue();
    }

    private OffsetDateTime requiredTimestamp(JsonNode object, String field) {
        String value = requiredText(object, field, 64);
        try {
            return OffsetDateTime.parse(value);
        } catch (DateTimeParseException exception) {
            throw new IllegalArgumentException(
                    "Invalid reservation CDC field: " + field,
                    exception);
        }
    }

    private String optionalText(JsonNode node) {
        return node.isTextual() && !node.textValue().isBlank() ? node.textValue() : null;
    }
}
