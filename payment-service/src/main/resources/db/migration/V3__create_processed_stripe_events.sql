-- Stripe delivers each webhook event at least once. The event ID is recorded in the same
-- transaction as the payment change the event caused, so a redelivery is acknowledged without
-- being applied twice. The Debezium connector lists its tables explicitly, so this one stays out
-- of Kafka.
CREATE TABLE payment_service.processed_stripe_events (
    event_id VARCHAR(255) PRIMARY KEY,
    event_type VARCHAR(100) NOT NULL,
    payment_intent_id VARCHAR(100) NOT NULL,
    processed_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);
