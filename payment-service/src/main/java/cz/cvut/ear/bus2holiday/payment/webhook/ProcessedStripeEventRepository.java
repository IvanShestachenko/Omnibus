package cz.cvut.ear.bus2holiday.payment.webhook;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ProcessedStripeEventRepository
        extends JpaRepository<ProcessedStripeEvent, String> {

    /**
     * Records an event ID unless it is already recorded.
     *
     * <p>A concurrent delivery of the same event waits on the primary key until the first
     * transaction ends, then inserts nothing, so exactly one of them goes on to apply the event.
     *
     * @return 1 if this call recorded it, 0 if it was already there
     */
    @Modifying
    @Query(
            value =
                    """
                    insert into payment_service.processed_stripe_events
                        (event_id, event_type, payment_intent_id, processed_at)
                    values (:eventId, :eventType, :paymentIntentId, current_timestamp)
                    on conflict (event_id) do nothing
                    """,
            nativeQuery = true)
    int recordIfAbsent(
            @Param("eventId") String eventId,
            @Param("eventType") String eventType,
            @Param("paymentIntentId") String paymentIntentId);
}
