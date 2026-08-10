package cz.cvut.ear.bus2holiday.messaging;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.Optional;

@Component
public class DebeziumEventParser {

    private final ObjectMapper objectMapper;

    public DebeziumEventParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public Optional<DatabaseChangeEvent> parse(byte[] value) throws IOException {
        if (value == null || value.length == 0) {
            return Optional.empty();
        }

        JsonNode root = objectMapper.readTree(value);
        JsonNode payload = root.has("payload") ? root.path("payload") : root;
        JsonNode source = payload.path("source");
        String table = textOrNull(source.path("table"));
        String operation = textOrNull(payload.path("op"));
        if (table == null || operation == null) {
            return Optional.empty();
        }

        JsonNode before = payload.path("before");
        JsonNode after = payload.path("after");
        JsonNode lsn = source.path("lsn");
        return Optional.of(
                new DatabaseChangeEvent(
                        table,
                        operation,
                        before.isMissingNode() || before.isNull() ? null : before,
                        after.isMissingNode() || after.isNull() ? null : after,
                        lsn.canConvertToLong() ? lsn.longValue() : null));
    }

    private String textOrNull(JsonNode node) {
        return node.isTextual() && !node.textValue().isBlank() ? node.textValue() : null;
    }
}
