ALTER TABLE payment_service.payments
    ADD COLUMN refund_transaction_id VARCHAR(100),
    ADD COLUMN refunded_at TIMESTAMP WITH TIME ZONE;

-- Older teaching deployments could already contain REFUNDED rows. Give those rows stable,
-- explicit evidence before enforcing the new refund-state invariant.
UPDATE payment_service.payments
SET refund_transaction_id = 'legacy_refund_' || id,
    refunded_at = COALESCE(updated_at, paid_at, created_at, CURRENT_TIMESTAMP),
    refunded_amount = amount
WHERE status = 'REFUNDED';

CREATE UNIQUE INDEX ux_payments_refund_transaction
    ON payment_service.payments (refund_transaction_id)
    WHERE refund_transaction_id IS NOT NULL;

ALTER TABLE payment_service.payments
    ADD CONSTRAINT chk_payments_refund_details CHECK (
        (
            status = 'REFUNDED'
            AND refunded_amount = amount
            AND refund_transaction_id IS NOT NULL
            AND refunded_at IS NOT NULL
        )
        OR (
            status <> 'REFUNDED'
            AND refunded_amount = 0
            AND refund_transaction_id IS NULL
            AND refunded_at IS NULL
        )
    ) NOT VALID;

ALTER TABLE payment_service.payments
    VALIDATE CONSTRAINT chk_payments_refund_details;
