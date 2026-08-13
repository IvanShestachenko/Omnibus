-- The payment model refactor changed V1 after it had already been applied in existing
-- environments. Keep V1 as the clean-install baseline and bring both upgraded and fresh
-- databases to the same runtime schema with a forward-only migration.

ALTER TYPE reservation_status ADD VALUE IF NOT EXISTS 'TIMED_OUT';

ALTER TABLE reservation
    ADD COLUMN IF NOT EXISTS currency VARCHAR(3);
UPDATE reservation
SET currency = 'CZK'
WHERE currency IS NULL;
ALTER TABLE reservation
    ALTER COLUMN currency SET DEFAULT 'CZK';
ALTER TABLE reservation
    ALTER COLUMN currency SET NOT NULL;
ALTER TABLE reservation
    ADD COLUMN IF NOT EXISTS cancel_reason VARCHAR(50);

ALTER TABLE reservation_passenger
    ADD COLUMN IF NOT EXISTS is_panoramic BOOLEAN;
UPDATE reservation_passenger
SET is_panoramic = FALSE
WHERE is_panoramic IS NULL;
ALTER TABLE reservation_passenger
    ALTER COLUMN is_panoramic SET DEFAULT FALSE;
ALTER TABLE reservation_passenger
    ALTER COLUMN is_panoramic SET NOT NULL;

ALTER TABLE payment
    ADD COLUMN IF NOT EXISTS refunded_amount NUMERIC(10,2);
UPDATE payment
SET refunded_amount = 0.00
WHERE refunded_amount IS NULL;
ALTER TABLE payment
    ALTER COLUMN refunded_amount SET DEFAULT 0.00;
ALTER TABLE payment
    ALTER COLUMN refunded_amount SET NOT NULL;
ALTER TABLE payment
    DROP CONSTRAINT IF EXISTS chk_payment_refunded_amount;
ALTER TABLE payment
    ADD CONSTRAINT chk_payment_refunded_amount CHECK (refunded_amount >= 0);

ALTER TABLE payment
    ALTER COLUMN transaction_id DROP NOT NULL;
ALTER TABLE payment
    ADD COLUMN IF NOT EXISTS payment_method_id VARCHAR(100);
ALTER TABLE payment
    ADD COLUMN IF NOT EXISTS error_message VARCHAR(1000);

-- Older databases stored the mock gateway payload as required JSONB. The current entity uses
-- nullable text so it can also preserve opaque responses from a future external gateway.
ALTER TABLE payment
    ADD COLUMN IF NOT EXISTS gateway_response TEXT;
ALTER TABLE payment
    DROP CONSTRAINT IF EXISTS payment_gateway_response_check;
ALTER TABLE payment
    ALTER COLUMN gateway_response DROP DEFAULT;
ALTER TABLE payment
    ALTER COLUMN gateway_response DROP NOT NULL;
ALTER TABLE payment
    ALTER COLUMN gateway_response TYPE TEXT USING gateway_response::text;

ALTER TABLE payment
    ADD COLUMN IF NOT EXISTS payment_token UUID;
UPDATE payment
SET payment_token = md5('payment:' || id::text)::uuid
WHERE payment_token IS NULL;
ALTER TABLE payment
    ALTER COLUMN payment_token SET NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS ux_payment_payment_token
    ON payment (payment_token);

-- PROCESSING existed in the old enum but no longer exists in the application state machine.
-- A process interrupted in that legacy state has no trustworthy completion result, so make it
-- retryable through the existing FAILED-payment path instead of leaving it permanently stuck.
UPDATE payment
SET status = 'FAILED'
WHERE status::text = 'PROCESSING';
