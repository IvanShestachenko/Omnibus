CREATE TABLE payment_service.payments (
    id UUID PRIMARY KEY,
    payment_token UUID NOT NULL UNIQUE,
    reservation_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    amount NUMERIC(10, 2) NOT NULL,
    refunded_amount NUMERIC(10, 2) NOT NULL DEFAULT 0.00,
    currency VARCHAR(3) NOT NULL,
    status VARCHAR(20) NOT NULL,
    payment_method_id VARCHAR(100) NOT NULL,
    external_transaction_id VARCHAR(100) UNIQUE,
    error_message VARCHAR(1000),
    paid_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT chk_payments_reservation_id CHECK (reservation_id > 0),
    CONSTRAINT chk_payments_user_id CHECK (user_id > 0),
    CONSTRAINT chk_payments_amount CHECK (amount > 0),
    CONSTRAINT chk_payments_refunded_amount
        CHECK (refunded_amount >= 0 AND refunded_amount <= amount),
    CONSTRAINT chk_payments_currency CHECK (currency = 'EUR'),
    CONSTRAINT chk_payments_status
        CHECK (status IN ('PENDING', 'COMPLETED', 'FAILED', 'CANCELLED', 'REFUNDED')),
    CONSTRAINT chk_payments_completion_details CHECK (
        status NOT IN ('COMPLETED', 'REFUNDED')
        OR (external_transaction_id IS NOT NULL AND paid_at IS NOT NULL)
    ),
    CONSTRAINT chk_payments_refund_state CHECK (
        (status = 'REFUNDED' AND refunded_amount = amount)
        OR (status <> 'REFUNDED' AND refunded_amount = 0)
    )
);

-- This database rule, rather than a process-local pre-check, prevents two pods from
-- creating concurrent active payment sessions for the same Core reservation.
CREATE UNIQUE INDEX ux_payments_active_reservation
    ON payment_service.payments (reservation_id)
    WHERE status IN ('PENDING', 'COMPLETED');

CREATE INDEX ix_payments_reservation_history
    ON payment_service.payments (reservation_id, created_at DESC);

CREATE INDEX ix_payments_user_history
    ON payment_service.payments (user_id, created_at DESC);
