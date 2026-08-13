-- Route-stop prices and reservation totals are persisted in the application's EUR base
-- currency. User currency preferences only affect presentation until an FX source exists.
UPDATE reservation
SET currency = 'EUR'
WHERE currency IS DISTINCT FROM 'EUR';

ALTER TABLE reservation
    ALTER COLUMN currency SET DEFAULT 'EUR';

-- Keep this migration in the expand phase: an old pod can still explicitly write
-- CZK while a rolling deployment replaces it. The EUR-only constraint belongs in
-- a later contract migration, after every running pod uses the new base currency.
