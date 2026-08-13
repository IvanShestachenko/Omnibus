CREATE TABLE payment_refund_command (
    -- Intentionally no FK: the immutable command must survive receipt/history cleanup.
    payment_id UUID PRIMARY KEY,
    reservation_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    amount NUMERIC(10,2) NOT NULL,
    currency VARCHAR(3) NOT NULL,
    external_transaction_id VARCHAR(100) NOT NULL UNIQUE,
    paid_at TIMESTAMPTZ NOT NULL,
    reason VARCHAR(64) NOT NULL,
    requested_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_payment_refund_command_reservation_id CHECK (reservation_id > 0),
    CONSTRAINT chk_payment_refund_command_user_id CHECK (user_id > 0),
    CONSTRAINT chk_payment_refund_command_amount CHECK (amount > 0),
    CONSTRAINT chk_payment_refund_command_currency CHECK (currency = 'EUR'),
    CONSTRAINT chk_payment_refund_command_reason CHECK (BTRIM(reason) <> '')
);

CREATE INDEX idx_payment_refund_command_requested_at
    ON payment_refund_command (requested_at);

-- Existing settlement decisions are durable, so the transport can safely replay them after
-- the connector starts capturing this table. The next MR enables the live producers.
INSERT INTO payment_refund_command (
    payment_id,
    reservation_id,
    user_id,
    amount,
    currency,
    external_transaction_id,
    paid_at,
    reason,
    requested_at
)
SELECT
    receipt.payment_id,
    receipt.reservation_id,
    receipt.user_id,
    receipt.amount,
    receipt.currency,
    receipt.external_transaction_id,
    receipt.paid_at,
    receipt.reason,
    receipt.processed_at
FROM payment_completion_receipt receipt
WHERE receipt.outcome = 'REFUND_REQUIRED'
ON CONFLICT (payment_id) DO NOTHING;

INSERT INTO payment_refund_command (
    payment_id,
    reservation_id,
    user_id,
    amount,
    currency,
    external_transaction_id,
    paid_at,
    reason,
    requested_at
)
SELECT
    receipt.payment_id,
    receipt.reservation_id,
    receipt.user_id,
    receipt.amount,
    receipt.currency,
    receipt.external_transaction_id,
    receipt.paid_at,
    CASE
        WHEN reservation.id IS NULL THEN 'reservation_missing_after_settlement'
        ELSE 'reservation_terminal_after_settlement'
    END,
    NOW()
FROM payment_completion_receipt receipt
LEFT JOIN reservation ON reservation.id = receipt.reservation_id
WHERE receipt.outcome = 'CONFIRMED'
  AND (
      reservation.id IS NULL
      OR reservation.status IN ('CANCELLED', 'EXPIRED', 'TIMED_OUT')
  )
ON CONFLICT (payment_id) DO NOTHING;
