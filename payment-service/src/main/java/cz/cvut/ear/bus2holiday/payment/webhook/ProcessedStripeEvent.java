package cz.cvut.ear.bus2holiday.payment.webhook;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.OffsetDateTime;

/**
 * A Stripe event this service has already acted on. Rows are written only by
 * {@link ProcessedStripeEventRepository#recordIfAbsent}; the mapping exists so the schema is
 * validated with the rest.
 */
@Entity
@Table(name = "processed_stripe_events", schema = "payment_service")
public class ProcessedStripeEvent {

    @Id
    @Column(name = "event_id", length = 255)
    private String eventId;

    @Column(name = "event_type", nullable = false, updatable = false, length = 100)
    private String eventType;

    @Column(name = "payment_intent_id", nullable = false, updatable = false, length = 100)
    private String paymentIntentId;

    @Column(name = "processed_at", nullable = false, updatable = false)
    private OffsetDateTime processedAt;

    protected ProcessedStripeEvent() {}

    public String getEventId() {
        return eventId;
    }

    public String getEventType() {
        return eventType;
    }

    public String getPaymentIntentId() {
        return paymentIntentId;
    }

    public OffsetDateTime getProcessedAt() {
        return processedAt;
    }
}
