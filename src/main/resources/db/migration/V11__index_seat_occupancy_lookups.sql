-- Seat occupancy is the most frequent read in the system: every search result, every seat map,
-- and every booking attempt resolves it by walking reservation_passenger -> reservation and
-- filtering on the trip. PostgreSQL does not index foreign keys on its own, so both sides of that
-- join were unindexed and the lookup degraded to sequential scans as the reservation history grew.

-- Serves "occupied seats for this trip" and the batched "for these trips" variant used by search.
-- The status column is second because every caller filters on the same active-status set once the
-- trip is fixed.
CREATE INDEX IF NOT EXISTS idx_reservation_trip_status
    ON reservation ("trip_id", "status");

-- Serves the join back to the passenger rows. seat_number is carried in the index so the
-- single-seat availability check under the advisory lock is answered without touching the heap.
CREATE INDEX IF NOT EXISTS idx_reservation_passenger_reservation_seat
    ON reservation_passenger ("reservation_id", "seat_number");

-- Superseded by the origin_route_stop_id / target_route_stop_id pair added to reservation in V3:
-- segments are derived from the reservation's route-stop range, so this table was never written to
-- and no entity, query, or CDC connector references it.
DROP TABLE IF EXISTS booked_segment;

-- Note: these indexes are built with a plain CREATE INDEX, which takes a write lock for the
-- duration. Flyway runs each migration inside a transaction and CREATE INDEX CONCURRENTLY cannot
-- run in one, so an online build would need this migration marked non-transactional. At the
-- current data volume the blocking build is measured in seconds and the added complexity is not
-- worth it.
