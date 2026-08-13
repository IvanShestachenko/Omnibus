CREATE TABLE payment_completion_receipt (
    payment_id UUID PRIMARY KEY,
    reservation_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    amount NUMERIC(10,2) NOT NULL,
    currency VARCHAR(3) NOT NULL,
    external_transaction_id VARCHAR(100) NOT NULL,
    paid_at TIMESTAMPTZ NOT NULL,
    outcome VARCHAR(32) NOT NULL,
    reason VARCHAR(64),
    reservation_status VARCHAR(32),
    trip_status VARCHAR(32),
    processed_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_payment_completion_receipt_reservation_id CHECK (reservation_id > 0),
    CONSTRAINT chk_payment_completion_receipt_user_id CHECK (user_id > 0),
    CONSTRAINT chk_payment_completion_receipt_amount CHECK (amount > 0),
    CONSTRAINT chk_payment_completion_receipt_currency CHECK (currency = 'EUR'),
    CONSTRAINT chk_payment_completion_receipt_outcome
        CHECK (outcome IN ('CONFIRMED', 'REFUND_REQUIRED')),
    CONSTRAINT chk_payment_completion_receipt_reason CHECK (
        (outcome = 'CONFIRMED' AND reason IS NULL)
        OR (outcome = 'REFUND_REQUIRED' AND reason IS NOT NULL)
    ),
    CONSTRAINT chk_payment_completion_receipt_status_pair CHECK (
        (reservation_status IS NULL) = (trip_status IS NULL)
    ),
    CONSTRAINT chk_payment_completion_receipt_reservation_status CHECK (
        reservation_status IS NULL
        OR reservation_status IN (
            'PENDING', 'CONFIRMED', 'CANCELLED', 'COMPLETED', 'EXPIRED', 'TIMED_OUT'
        )
    ),
    CONSTRAINT chk_payment_completion_receipt_trip_status CHECK (
        trip_status IS NULL
        OR trip_status IN ('SCHEDULED', 'IN_PROGRESS', 'COMPLETED', 'CANCELLED')
    ),
    CONSTRAINT chk_payment_completion_receipt_confirmed_snapshot CHECK (
        outcome <> 'CONFIRMED'
        OR (
            reservation_status IS NOT NULL
            AND trip_status IS NOT NULL
            AND reservation_status = 'CONFIRMED'
            AND trip_status IN ('SCHEDULED', 'IN_PROGRESS')
        )
    )
);

CREATE UNIQUE INDEX ux_payment_completion_receipt_external_transaction
    ON payment_completion_receipt (external_transaction_id);

CREATE UNIQUE INDEX ux_payment_completion_receipt_confirmed_reservation
    ON payment_completion_receipt (reservation_id)
    WHERE outcome = 'CONFIRMED';

CREATE INDEX idx_payment_completion_receipt_reservation_history
    ON payment_completion_receipt (reservation_id, processed_at DESC);
