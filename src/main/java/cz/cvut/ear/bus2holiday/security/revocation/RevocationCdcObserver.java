package cz.cvut.ear.bus2holiday.security.revocation;

import cz.cvut.ear.bus2holiday.messaging.CdcBatchObserver;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Component
@ConditionalOnProperty(prefix = "app.cdc", name = "enabled", havingValue = "true")
public class RevocationCdcObserver implements CdcBatchObserver {

    private static final Logger LOG = LoggerFactory.getLogger(RevocationCdcObserver.class);

    private final RevocationSyncState syncState;
    private final RevocationCacheReconciler reconciler;
    private final Set<String> expectedTopics;
    private final String heartbeatTopic;

    public RevocationCdcObserver(
            RevocationSyncState syncState,
            RevocationCacheReconciler reconciler,
            @Value("${app.cdc.topic}") String invalidationTopic,
            @Value("${app.cdc.heartbeat-topic}") String heartbeatTopic) {
        this.syncState = syncState;
        this.reconciler = reconciler;
        this.expectedTopics = Set.of(invalidationTopic, heartbeatTopic);
        this.heartbeatTopic = heartbeatTopic;
    }

    @Override
    public void onBatchProcessed(
            List<ConsumerRecord<byte[], byte[]>> records,
            Consumer<byte[], byte[]> consumer) {
        try {
            Set<TopicPartition> assignment = consumer.assignment();
            Set<String> assignedTopics = assignment.stream()
                    .map(TopicPartition::topic)
                    .collect(java.util.stream.Collectors.toSet());
            if (!assignedTopics.containsAll(expectedTopics)) {
                return;
            }
            Map<TopicPartition, Long> endOffsets = consumer.endOffsets(assignment);
            boolean caughtUp = assignment.stream()
                    .allMatch(partition -> consumer.position(partition) >= endOffsets.get(partition));
            if (!caughtUp) {
                return;
            }

            long newestHeartbeatTimestamp = records.stream()
                    .filter(record -> heartbeatTopic.equals(record.topic()))
                    .mapToLong(ConsumerRecord::timestamp)
                    .max()
                    .orElse(-1L);
            if (newestHeartbeatTimestamp < 0) {
                return;
            }

            if (!syncState.isCdcBootstrapComplete()) {
                reconciler.reconcileAfterCdcBootstrap();
                return;
            }
            syncState.markCdcCaughtUp(Instant.ofEpochMilli(newestHeartbeatTimestamp));
        } catch (RuntimeException ex) {
            syncState.markCdcUncertain();
            LOG.warn("Could not verify CDC consumer lag; using PostgreSQL authorization fallback", ex);
        }
    }

    @Override
    public void onProcessingFailure() {
        syncState.markCdcUncertain();
    }
}
