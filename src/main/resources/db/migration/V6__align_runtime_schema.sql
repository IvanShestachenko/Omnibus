-- The current Trip entity prices route segments through route_stop.base_price_from_origin and
-- trip.price_koefficient. V1's required trip.price column is no longer mapped, so every current
-- INSERT omitted it and failed on a clean Flyway-managed database.
ALTER TABLE trip DROP COLUMN IF EXISTS price;

-- Reservation totals use EUR as their persisted base currency. Currency conversion is a
-- presentation concern until an authoritative FX source is integrated.
UPDATE payment SET currency = 'EUR' WHERE currency <> 'EUR';
ALTER TABLE payment ALTER COLUMN currency SET DEFAULT 'EUR';
ALTER TABLE payment
    DROP CONSTRAINT IF EXISTS chk_payment_currency;
ALTER TABLE payment
    ADD CONSTRAINT chk_payment_currency CHECK (currency = 'EUR');

-- Match the uniqueness declared by the JPA entities. These indexes also make the opt-in demo
-- seed deterministic across restarts. V1 did not enforce these constraints, so preserve every
-- legacy row while giving only duplicate names a deterministic, visibly legacy-qualified name.
WITH ranked_routes AS (
    SELECT
        id,
        name,
        ROW_NUMBER() OVER (PARTITION BY name ORDER BY id) AS duplicate_number
    FROM route
)
UPDATE route target
SET name = LEFT(ranked.name, 210) || ' [legacy duplicate ' || ranked.id || ']'
FROM ranked_routes ranked
WHERE target.id = ranked.id
  AND ranked.duplicate_number > 1;

WITH ranked_terminals AS (
    SELECT
        id,
        name,
        ROW_NUMBER() OVER (PARTITION BY name ORDER BY id) AS duplicate_number
    FROM terminal
    WHERE name IS NOT NULL
)
UPDATE terminal target
SET name = LEFT(ranked.name, 210) || ' [legacy duplicate ' || ranked.id || ']'
FROM ranked_terminals ranked
WHERE target.id = ranked.id
  AND ranked.duplicate_number > 1;

CREATE UNIQUE INDEX IF NOT EXISTS ux_route_name ON route (name);
CREATE UNIQUE INDEX IF NOT EXISTS ux_terminal_name ON terminal (name) WHERE name IS NOT NULL;

-- Normalize legacy values before enforcing the currency set supported by both API and UI.
UPDATE "user"
SET preferred_currency = 'EUR'
WHERE preferred_currency NOT IN ('EUR', 'CZK', 'USD', 'UAH', 'GBP');

ALTER TABLE "user"
    DROP CONSTRAINT IF EXISTS chk_user_preferred_currency;
ALTER TABLE "user"
    ADD CONSTRAINT chk_user_preferred_currency
        CHECK (preferred_currency IN ('EUR', 'CZK', 'USD', 'UAH', 'GBP'));
