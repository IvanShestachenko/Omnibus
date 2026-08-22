package cz.cvut.ear.bus2holiday.messaging;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;

import java.util.List;

/** Observes a successfully applied CDC poll, including Debezium heartbeat records. */
public interface CdcBatchObserver {

    void onBatchProcessed(
            List<ConsumerRecord<byte[], byte[]>> records,
            Consumer<byte[], byte[]> consumer);

    void onProcessingFailure();
}
