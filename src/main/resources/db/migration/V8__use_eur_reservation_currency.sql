-- Route-stop prices and reservation totals are persisted in the application's EUR base
-- currency. User currency preferences only affect presentation until an FX source exists.
UPDATE reservation
SET currency = 'EUR'
WHERE currency IS DISTINCT FROM 'EUR';

ALTER TABLE reservation
    ALTER COLUMN currency SET DEFAULT 'EUR';
ALTER TABLE reservation
    DROP CONSTRAINT IF EXISTS chk_reservation_currency;
ALTER TABLE reservation
    ADD CONSTRAINT chk_reservation_currency CHECK (currency = 'EUR');
