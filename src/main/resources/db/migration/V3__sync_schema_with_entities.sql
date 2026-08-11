-- V1 predates several entity changes that were only ever applied via Hibernate's
-- ddl-auto=update (Flyway was disabled at the time). This migration catches the
-- schema up to what the entities actually require. Every statement is guarded so it
-- is a safe no-op on deployments where ddl-auto=update already added these columns.

CREATE TABLE IF NOT EXISTS drivers_on_routes (
    "driver_id" BIGINT NOT NULL REFERENCES driver("user_id") ON DELETE CASCADE ON UPDATE CASCADE,
    "route_id" BIGINT NOT NULL REFERENCES route("id") ON DELETE CASCADE ON UPDATE CASCADE,
    PRIMARY KEY ("driver_id", "route_id")
);

ALTER TABLE "user" ADD COLUMN IF NOT EXISTS "avatar_data" TEXT;
ALTER TABLE "user" ADD COLUMN IF NOT EXISTS "country" VARCHAR(100);
ALTER TABLE "user" ADD COLUMN IF NOT EXISTS "preferred_currency" VARCHAR(10) NOT NULL DEFAULT 'EUR';

ALTER TABLE route_stop ADD COLUMN IF NOT EXISTS "base_price_from_origin" NUMERIC(10,2) NOT NULL DEFAULT 0;

ALTER TABLE trip ADD COLUMN IF NOT EXISTS "price_koefficient" NUMERIC(3,2) NOT NULL DEFAULT 1;
ALTER TABLE trip ADD COLUMN IF NOT EXISTS "reverse" BOOLEAN NOT NULL DEFAULT FALSE;

-- NOT NULL is safe here: this branch only ever runs against a genuinely empty
-- reservation table (any deployment where these columns didn't already exist has
-- also never had rows, since the current entity model requires them to function).
ALTER TABLE reservation ADD COLUMN IF NOT EXISTS "origin_route_stop_id" BIGINT NOT NULL REFERENCES route_stop("id");
ALTER TABLE reservation ADD COLUMN IF NOT EXISTS "target_route_stop_id" BIGINT NOT NULL REFERENCES route_stop("id");

ALTER TABLE reservation_passenger ADD COLUMN IF NOT EXISTS "seat_number" VARCHAR(10) NOT NULL DEFAULT '';
