# Cache Invalidation Architecture & Design

## 1. Architectural Decisions & Rationale

* **Debezium CDC (Eliminating the Dual-Write / Secondary Write Problem):**
  Debezium captures row-level mutations directly from the PostgreSQL Write-Ahead Log (WAL), eliminating the need to manually trigger invalidation events inside mutating service methods. Manual event dispatching introduces the "secondary write problem" — risk of data inconsistency if a database transaction commits but the event dispatch fails (or vice versa). Reading WAL guarantees that an invalidation event is published asynchronously if and only if the underlying database transaction has successfully committed.

* **Caffeine vs. Redis (In-Memory Caching Strategy):**
  Caffeine stores dedicated cache-specific DTOs — flat, self-contained copies of the corresponding database table records — directly in the application's in-process memory. These are not the API-layer DTOs already implemented in the project, but purpose-built read models with no cross-references between cache entries. This eliminates serialization and network round-trips on every cache read, unlike Redis where each `get` involves a network call and byte-level de/serialization. The trade-off is that Caffeine is per-instance rather than shared: with up to 5 running core backend instances, invalidation events must be fan-out delivered to all instances. Given the small total dataset size (terminals, routeStops, trips) and low invalidation frequency (up to 1,000 operations per day), this overhead is negligible and does not justify the operational complexity of deploying and maintaining an external Redis cluster.

* **Cluster Topology & Kafka Fan-Out (Trade-off of Per-Instance Cache):**
  The core backend auto-scales up to a maximum of 5 container instances under peak autoscaler load. Because Caffeine is a per-instance local cache (not shared), the invalidation pipeline must deliver each CDC event to every running instance independently. Kafka is configured for broadcast/fan-out delivery — each instance registers under its own unique consumer group, guaranteeing that all 5 instances receive and apply every invalidation event simultaneously. This is a direct consequence of choosing Caffeine over a shared distributed cache such as Redis.

* **DDD Modular Architecture Boundary:**
  The Caffeine cache layer and its corresponding Kafka CDC consumer logic are implemented as an independent, self-contained module within the core backend's Domain-Driven Design (DDD) modular architecture. This isolates cache lifecycle management from core business modules (such as Booking, Trip Execution, or Fleet Management).

---

## 2. Invalidation Trigger & Payload Matrix

In all cases, events carry the full `AFTER` snapshot (fat event) to maintain idempotency, prevent race conditions, and eliminate any follow-up database queries.

| Cache Map | Event Payload | Trigger Operations |
|---|---|---|
| `terminals` | Flat `TerminalCacheDto` (`AFTER` snapshot of `terminal` table record) | INSERT, UPDATE, DELETE in `terminal` |
| `routeStops` (byTerminalId) | Flat `RouteStopCacheDto` (`AFTER` snapshot of `route_stop` table record) | INSERT, UPDATE, DELETE in `route_stop` |
| `routeStops` (byRouteId) | Same `RouteStopCacheDto` instances (shared references, no data duplication) | INSERT, UPDATE, DELETE in `route_stop` |
| `trips` (byTripId) | Flat `TripCacheDto` (`AFTER` snapshot of `trip` table record) | INSERT (create entry), UPDATE (in-place DTO update if `SCHEDULED`/`IN_PROGRESS`; evict entry if `CANCELLED`/`COMPLETED`), DELETE (evict entry) |
| `trips` (byRouteId) | Same `TripCacheDto` instances (shared references, no data duplication) | INSERT (add DTO reference), UPDATE (in-place DTO update if `SCHEDULED`/`IN_PROGRESS`; evict reference if `CANCELLED`/`COMPLETED`), DELETE (evict reference) |
| `bannedUsers` | `{ userId, isBanned }` (`AFTER` snapshot of `users.is_banned`) | UPDATE `users.is_banned` |

### Note: Dual-Index Structure of routeStops and trips

Both `routeStops` and `trips` caches are implemented with **dual internal `HashMap` indexes within their respective modules**, holding shared references to flat DTO objects without data duplication:

- **`routeStops` cache:**
  - **`byTerminalId: Map<Long, List<RouteStopCacheDto>>`** — forward index for O(1) lookup by `terminalId` during main search query route filtering.
  - **`byRouteId: Map<Long, List<RouteStopCacheDto>>`** — inverted index for O(1) lookup by `routeId` when constructing trip details.
- **`trips` cache:**
  - **`byTripId: Map<Long, TripCacheDto>`** — primary index for O(1) direct lookup by `tripId` when handling `GET /api/trips/{id}` requests.
  - **`byRouteId: Map<Long, List<TripCacheDto>>`** — secondary index for O(1) lookup of candidate trips by `routeId` during main search query processing.

On receiving a single fat CDC event for either table, the corresponding module invalidation handler updates both internal indexes atomically in a single operation.

### Note: Foreign Key Immutability Constraint (`updatable = false`)

Relational identity attributes (`trip.route_id`, `route_stop.route_id`, `route_stop.terminal_id`) are enforced as immutable at both the JPA layer (`@Column(updatable = false)`) and database constraint level:

- In the domain, changing a trip's route or a stop's terminal is modeled as record deletion/cancellation and creation of a new entity, rather than mutating an existing record's foreign key.
- This constraint guarantees that an `UPDATE` event never alters grouping keys across cache indexes (`route_id`, `terminal_id`), simplifying cache invalidation logic to atomic in-place replacement without index migration overhead.

### Note: Two-Stage Invalidation for List-Valued Indexes

For indexes storing collection values (`Map<Long, List<CacheDto>>`, such as `routeStops.byTerminalId`, `routeStops.byRouteId`, and `trips.byRouteId`), cache invalidation upon receiving a Debezium fat event follows a two-stage resolution process:

1. **Stage 1 (Grouping Key Lookup — $O(1)$):** Retrieve the target `List<CacheDto>` using the event's grouping foreign key (`event.terminalId` or `event.routeId`).
2. **Stage 2 (Record ID Matching within List):** Locate the target element inside the list by matching its own record primary key (`dto.id == event.id`).
3. **Stage 3 (Operation Execution):**
   - **`UPDATE` (`op: 'u'`):** Mutate fields of the located DTO in-place (or replace the element in the list).
   - **`DELETE` (`op: 'd'`):** Remove the matched element from the list. When references are cleared from both dual-indexes, the object is automatically reclaimed by Java Garbage Collection.
   - **`CREATE` (`op: 'c'`):** Append the new flat DTO to the list.

*Exception:* Primary index `trips.byTripId` (`Map<Long, TripCacheDto>`) uses direct single-stage $O(1)$ key operations (`put(id, dto)` or `remove(id)`).

### Note: Lightweight bannedUsers Cache & Selective UPDATE Invalidation

The `bannedUsers` cache (`Map<Long userId, Boolean isBanned>`) handles user ban status updates with minimal overhead:

- **Selective Debezium Filtering:** Debezium PostgreSQL connector is configured via `column.include.list` to emit only `{id, is_banned}` fields on `users` table WAL mutations to keep CDC events and cache entries lightweight, as ban/unban status is the only field required for security checks.
- **Exclusive UPDATE Event Consumer:** The consumer ignores `INSERT` (new users are unbanned by default) and `DELETE` operations (banned users cannot perform self-service account deletion). It listens **exclusively to `UPDATE` events on `users.is_banned`** (ban / unban admin actions).

---

## 3. Scheduled Refresh & Container Lifecycle (Readiness Probe Gate)

* **12-Hour Scheduled Seamless Refresh (Safety Guard):**
  As a fallback protection against missed CDC events or invalidation glitches, a single Spring `@Scheduled` background method seamlessly reloads all 4 static/schedule cache maps (`terminals`, `routeStops.byTerminalId`, `routeStops.byRouteId`, `trips.byTripId`, `trips.byRouteId`) every 12 hours. Reloading is atomic and seamless (populating a background map before swapping references), preventing cache stampede under heavy load.

* **Container Startup Warmup (Readiness Probe Gate):**
  When a new core backend container instance boots up, application startup executes an initial cache warmup prior to opening HTTP ports. The Kubernetes readiness probe gates traffic (`GET /actuator/health/readiness`), ensuring the container only marks itself ready to accept user requests once all 6 Caffeine cache maps are fully populated.
