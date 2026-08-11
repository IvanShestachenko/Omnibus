package cz.cvut.ear.bus2holiday.messaging;

import java.util.List;

/** Receives one Kafka batch after Debezium envelopes have been parsed. */
public interface CacheInvalidationHandler {

    void handle(List<DatabaseChangeEvent> events);

    /** Conservative fallback for a record whose affected table cannot be determined. */
    void invalidateAll();
}
