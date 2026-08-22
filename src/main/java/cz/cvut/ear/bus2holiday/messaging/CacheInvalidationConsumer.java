package cz.cvut.ear.bus2holiday.messaging;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Component
@ConditionalOnProperty(prefix = "app.cdc", name = "enabled", havingValue = "true")
public class CacheInvalidationConsumer {

    private static final Logger LOG = LoggerFactory.getLogger(CacheInvalidationConsumer.class);

    private final DebeziumEventParser parser;
    private final List<CacheInvalidationHandler> handlers;
    private final List<CdcBatchObserver> observers;
    private final String heartbeatTopic;

    public CacheInvalidationConsumer(
            DebeziumEventParser parser,
            List<CacheInvalidationHandler> handlers,
            List<CdcBatchObserver> observers,
            @Value("${app.cdc.heartbeat-topic}") String heartbeatTopic) {
        this.parser = parser;
        this.handlers = List.copyOf(handlers);
        this.observers = List.copyOf(observers);
        this.heartbeatTopic = heartbeatTopic;
    }

    @KafkaListener(
            topics = {
                "${app.cdc.topic}",
                "${app.cdc.reservations-topic}",
                "${app.cdc.heartbeat-topic}"
            },
            groupId = "${app.cdc.consumer-group-id}")
    public void onDatabaseChanges(
            List<ConsumerRecord<byte[], byte[]>> records,
            org.apache.kafka.clients.consumer.Consumer<byte[], byte[]> consumer) {
        List<DatabaseChangeEvent> events = new ArrayList<>(records.size());
        boolean conservativeInvalidationRequired = false;
        for (ConsumerRecord<byte[], byte[]> record : records) {
            if (heartbeatTopic.equals(record.topic())) {
                continue;
            }
            try {
                Optional<DatabaseChangeEvent> event = parser.parse(record.value());
                event.ifPresent(events::add);
                if (event.isEmpty() && record.value() != null) {
                    conservativeInvalidationRequired = true;
                    LOG.warn(
                            "CDC record has no Debezium table envelope; invalidating all local caches"
                                    + " before acknowledging topic {} partition {} offset {}",
                            record.topic(),
                            record.partition(),
                            record.offset());
                }
            } catch (IOException ex) {
                conservativeInvalidationRequired = true;
                LOG.warn(
                        "Malformed CDC event requires conservative local cache invalidation from"
                                + " topic {} partition {} offset {}",
                        record.topic(),
                        record.partition(),
                        record.offset(),
                        ex);
            }
        }

        try {
            if (conservativeInvalidationRequired) {
                handlers.forEach(CacheInvalidationHandler::invalidateAll);
            }
            if (!events.isEmpty()) {
                handlers.forEach(handler -> handler.handle(events));
            }
            if (conservativeInvalidationRequired) {
                observers.forEach(CdcBatchObserver::onProcessingFailure);
            } else {
                observers.forEach(observer -> observer.onBatchProcessed(records, consumer));
            }
        } catch (RuntimeException ex) {
            failClosed();
            throw ex;
        }
    }

    private void failClosed() {
        handlers.forEach(handler -> {
            try {
                handler.invalidateAll();
            } catch (RuntimeException ex) {
                LOG.error("Cache invalidation handler also failed during fail-closed cleanup", ex);
            }
        });
        observers.forEach(observer -> {
            try {
                observer.onProcessingFailure();
            } catch (RuntimeException ex) {
                LOG.error("CDC observer also failed while entering fail-closed mode", ex);
            }
        });
    }
}
