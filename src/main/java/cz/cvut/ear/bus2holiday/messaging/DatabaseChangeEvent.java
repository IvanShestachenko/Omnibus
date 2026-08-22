package cz.cvut.ear.bus2holiday.messaging;

import com.fasterxml.jackson.databind.JsonNode;

/** Minimal, application-facing view of a Debezium PostgreSQL change event. */
public record DatabaseChangeEvent(
        String table,
        String operation,
        JsonNode before,
        JsonNode after,
        Long logSequenceNumber) {

    public static final String CACHE_BOOTSTRAP_TABLE = "__cache_bootstrap";
}
