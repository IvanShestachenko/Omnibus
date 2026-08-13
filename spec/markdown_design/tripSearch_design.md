# Trip Search Architecture & Data Flow Design

This document specifies the technical design for the high-performance Trip Search module within the Omnibus system. It defines the collaboration between browser local storage caching, in-memory Caffeine caches on the backend, and optimized relational database queries to resolve available seats.

---

## 1. Overview & Architectural Goals

The key objective of the Trip Search module is to allow users (both anonymous **`Guest`** and logged-in **`Passenger`** accounts) to find available bus connections that can be booked. 

The design aims to:
1. **Minimize Server Load:** Avoid database queries for static autocomplete dictionary data (Terminals).
2. **Zero DB Reads for Routing:** Execute route matching and trip schedule filtering entirely in-memory using Caffeine caches.
3. **Database Delegation for Segment Occupancy:** Delegate the complex mathematical segment-collision and seat reservation logic to PostgreSQL, returning flat projections (occupied seat numbers) and bus total capacity to avoid loading heavy entity graphs into memory.

---

## 2. Frontend Autocomplete & LocalStorage Caching

To prevent typing latency and API Gateway spamming, search autocompletion is performed entirely client-side on the React SPA.

### A. Lifecycle & Eviction Logic
1. **Cache Structure in LocalStorage:** The terminals are cached as a JSON object containing the payload and a write timestamp:
   ```json
   {
     "timestamp": 1785135200000,
     "data": [...]
   }
   ```
2. **Initial Mount:** When the React search panel component mounts, it checks `localStorage` for the `terminals` key:
   * **Cache Hit (Fresh):** If the data exists and the elapsed time since `timestamp` is less than the **24-hour TTL**, the app loads the terminals directly into React state.
   * **Cache Miss / Empty Cache:** The app displays a loading state, executes a `GET /api/trip-search/terminals` request, writes the response to `localStorage` with a fresh `timestamp`, and loads the data into React state.
3. **On-Focus Validation (Stale-While-Revalidate):** If a user returns to a stale tab or has a stale `localStorage` cache:
   * Clicking or focusing on the "From" or "To" input fields triggers a check.
   * **If the cache is expired (older than 24 hours):** To ensure a zero-latency UX, the app **does not show a loader or clear the input**. Instead, it immediately renders the "stale" terminals from the cache so the user can start typing right away.
   * Simultaneously, it triggers a silent background `GET /api/trip-search/terminals` call. Once resolved, the React state and `localStorage` are updated with the fresh data seamlessly in the background.
4. **In-Memory Keystroke Filtering:** As the user types, suggestions are resolved instantly in-memory using standard JavaScript filtering (e.g. `terminals.filter(...)`). **No AJAX requests are sent during typing.**

### B. "All Stations" Virtual Terminal Mapping
* If a city contains multiple terminals, the frontend suggestions list displays a virtual option named **"All stations"** (e.g. "Prague, All stations").
* This virtual terminal is assigned a **negative ID** (e.g., `-1001` or `-1002`).
* When chosen, the frontend submits the query using this negative ID alongside the city name:
  `GET /api/trip-search/trips?fromCity=Prague&fromTerminalId=-1001&toCity=Berlin&toTerminalId=-1002&date=2026-07-28`

---

## 3. Backend Request Processing Flow (`GET /api/trip-search/trips`)

The backend processes the search parameters using a hybrid architecture that combines Caffeine cache reads (for static data and routing) and optimized database queries (for dynamic reservations).

### Step 1: Parameter Normalization & Terminal Validation (`terminals` Cache)
* The `fromTerminalId` and `toTerminalId` parameters are verified:
  * Positive IDs (e.g. `toTerminalId = 5`) are kept as-is: `toTerminalIds = [5]`.
  * Negative/Zero IDs (e.g. `fromTerminalId = -1001`) indicate an "All stations" city search. The service queries the **Caffeine `terminals` cache** (`Map<Long, TerminalCacheDto>`) to retrieve the IDs of all terminals in that city: `fromTerminalIds = [1, 3]`.
* If either set is empty, the service validates it immediately as a bad/non-existent query and returns an empty list, avoiding any further processing.

### Step 2: Route Matching (`routeStops` Cache, `byTerminalId` Index)
* The service queries the **Caffeine `routeStops` cache** using its **`byTerminalId` inverted index** (`Map<Long, List<RouteStopCacheDto>>`).
* It performs a fast set-membership match to find route candidates:
  * The route must contain a stop `A` where `A.terminalId` is in `fromTerminalIds`.
  * The route must contain a stop `B` where `B.terminalId` is in `toTerminalIds`.
* The sequence order of the stops does not matter at this stage (to support bidirectional route reuse).
* It returns matching route IDs (e.g., `[15]`).

### Step 3: Trip & Direction Filtering (`trips` Cache, `byRouteId` Index)
* The service queries the **Caffeine `trips` cache** using its **`byRouteId` secondary index** (`Map<Long, List<TripCacheDto>>`) to load candidate trip DTOs for matching route IDs on the selected date.
* Each entry in the cache is a flat `TripCacheDto` — a flat copy of database table `trip` record only, with no nested objects or entity graphs.
* For each candidate trip DTO, it validates:
  * **Status Check:** The trip must not be cancelled (`status != 'CANCELLED'`).
  * **Departure Time Check:** The bus must not have already left the user's departure stop (`boardingStop.departureTime > current_time`).
  * **Travel Direction:** It validates the travel direction against the trip's **`reverse`** flag by comparing the sequence orders of the resolved departure stop `A` and arrival stop `B` on the route:
    * If `A.sequenceOrder < B.sequenceOrder` (boarding stop is before exit stop): matches trips where **`reverse = false`**.
    * If `A.sequenceOrder > B.sequenceOrder` (boarding stop is after exit stop): matches trips where **`reverse = true`**.
* Only trips matching all these validation criteria are kept.

### Step 4: Segment Occupancy & Capacity Check (PostgreSQL Database)
* Since reservations are highly dynamic, they cannot be statically cached. To avoid the N+1 query problem, the service collects the IDs of all candidate trips and queries the database in a single batch (bulk) request with a JOIN on `bus`.
* The database query performs an **interval overlap check** and returns flat projections containing the trip ID, occupied seat number, and total bus seats capacity (`b.total_seats`).
* In application memory, the service:
  * Groups occupied seats by trip ID.
  * Subtracts occupied seats count from `b.total_seats` to calculate available seats.
  * **Note on Filtering:** The service **does not** filter out trips where `availableSeats.size() < passengers` at the search stage. Instead, it returns the full DTO to the client. This allows the React frontend to display the trip with appropriate statuses like "Sold out" (when 0 seats are available) or "Not enough seats" (when fewer seats than requested are available). Hard validation for seat availability is performed later during the booking stage.

### Step 5: DTO Mapping & Enrichment
* All candidate trips are mapped to `TripResponse` DTOs (including their `availableSeats` list).
* Terminal names (e.g. "Florenc", "ZOB") are populated directly using the `TerminalCacheDto` items resolved during Step 1 from the Caffeine `terminals` cache.
* The API returns the list of matching trips with their exact seat map status.

---

## 4. SQL Segment Collision Optimization (Batch / Bulk Query)

To minimize database roundtrips and avoid loading heavy `Reservation` entity trees, a single native bulk query with projection is used to fetch occupied seats and total bus capacity for all candidate trips:

```sql
SELECT 
  r.trip_id          AS tripId, 
  rp.seat_number     AS seatNumber,
  b.total_seats      AS totalSeats
FROM reservation r
JOIN reservation_passenger rp ON r.id = rp.reservation_id 
JOIN trip t                   ON r.trip_id = t.id
JOIN bus b                    ON t.bus_id = b.id
JOIN route_stop ors           ON ors.id = r.origin_route_stop_id 
JOIN route_stop trs           ON trs.id = r.target_route_stop_id 
WHERE r.trip_id IN (:tripIds) 
  AND r.status NOT IN ('CANCELLED', 'TIMED_OUT') 
  AND (
      -- Checks if the user's travel interval overlaps with the existing reservation interval
      (ors.sequence_order < :maxQuery AND :minQuery < trs.sequence_order) OR 
      (trs.sequence_order < :maxQuery AND :minQuery < ors.sequence_order)
  );
```

### Overlap Math Explanation

We want to find if an existing booking interval `[Start, End]` overlaps with the user's requested travel segment `[minQuery, maxQuery]`.

Two intervals overlap in all cases **except** when they are completely separated:
1. The booking ends before or at the start of our journey (`End <= minQuery`).
2. The booking starts at or after the end of our journey (`Start >= maxQuery`).

Negating these two non-overlapping conditions gives us the simple predicate for an **overlap**:
* The booking starts **before** our journey ends: `Start < maxQuery`
* **AND** the booking ends **after** our journey starts: `End > minQuery`

#### Visual Examples (User requests segment from Stop 2 to Stop 4):
* **User Query:** `           [Stop 2 === Stop 3 === Stop 4]` (minQuery = 2, maxQuery = 4)
* **Overlapping Bookings (Seat is occupied):**
  * Same segment `[2, 4]`:   `     [Stop 2 === Stop 3 === Stop 4]` (`Start < 4` and `End > 2`)
  * Starts earlier `[1, 3]`: `[Stop 1 === Stop 2 === Stop 3]`       (`Start < 4` and `End > 2`)
  * Ends later `[3, 5]`:     `                 [Stop 3 === Stop 4 === Stop 5]` (`Start < 4` and `End > 2`)
* **Non-Overlapping Bookings (Seat is free):**
  * Ends before `[1, 2]`:    `[Stop 1 === Stop 2]`                 (fails `End > 2`)
  * Starts after `[4, 5]`:   `                         [Stop 4 === Stop 5]` (fails `Start < 4`)

#### Handling Direction (Direct vs. Reverse Trips):
Depending on the direction of the scheduled trip, the sequence of stops is reversed:
* **For Direct Trips (`reverse = false`):** The reservation starts at `ors` (origin) and ends at `trs` (target).
  `ors.sequence_order < :maxQuery AND :minQuery < trs.sequence_order`
* **For Reverse Trips (`reverse = true`):** The reservation starts at `trs` (target) and ends at `ors` (origin).
  `trs.sequence_order < :maxQuery AND :minQuery < ors.sequence_order`

This calculation is evaluated extremely quickly on the database side using indexes on the foreign keys and sequence orders.

---

## 5. Trip Selection & Detail Validation (`GET /api/trip-search/trips/{id}`)

Once the user selects a specific trip from the search results to proceed to booking, the flow proceeds to authentication pre-screening, verification, and detail enrichment:

1. **Authentication & Early Shielding (Spring Security Filter Chain):**
   * Access to `GET /api/trip-search/trips/{id}?fromTerminalId=:fromTerminalId&toTerminalId=:toTerminalId` is **authenticated** (`@PreAuthorize("isAuthenticated()")`, requiring `Authorization: Bearer <JWT>`). It is accessible to any logged-in user (Passenger, Admin, Driver). Unauthenticated guests clicking an available trip triggers the frontend "Authentication required" modal prompting login or registration.
   * **Early Shielding Rationale:** Initiating booking or inspecting trip details as an unauthenticated guest is forbidden since reservations must be associated with a valid user account. Requiring authentication at this stage prevents unauthenticated booking attempts and enables instant pre-filling of user profile data (name, email, phone, currency) on the booking screen.
   * `Spring Security Filter Chain` validates the JWT token via public RSA key, sets `SecurityContext`, and checks if the `user_id` is present in the `bannedUsers` Caffeine cache map (returning `403 Forbidden` if banned).

2. **`trips` Cache Lookup (`byTripId` Primary Index):**
   * The backend queries the Caffeine `trips` cache using the `byTripId` primary index (`Map<Long, TripCacheDto>`).
   * **Fail-Fast Check 1:** If the trip is not found in cache or `status == 'CANCELLED'`, execution immediately **fails fast** throwing `TripNotFoundException` / `TripCancelledException`. `GlobalExceptionHandler` maps it to a **`404 Not Found`** or **`409 Conflict`** HTTP response. Frontend displays an error modal ("Selected trip is no longer available") and redirects to the search page.

3. **`routeStops` Cache Lookup (`byRouteId` Forward Index):**
   * The backend queries the Caffeine `routeStops` cache using the `byRouteId` forward index (`Map<Long, List<RouteStopCacheDto>>`) by `trip.routeId`.
   * The exact departure time at the user's selected boarding terminal (`fromTerminalId`) is computed.
   * **Fail-Fast Check 2:** If `boardingStop.departureTime <= current_time`, execution immediately **fails fast** throwing `TripAlreadyDepartedException`. `GlobalExceptionHandler` maps it to a **`409 Conflict`** HTTP response. Frontend displays a warning modal ("Selected trip has already departed") and redirects to search results.

4. **`terminals` Cache Enrichment:**
   * Terminal names and cities for all route stops are resolved from the Caffeine `terminals` cache (`Map<Long, TerminalCacheDto>`).

5. **PostgreSQL DB Query (`bus` & Occupied Seats):**
   * A single SQL query is executed to fetch occupied seat numbers, bus layout, and bus name (`b.seat_layout`, `b.name`):
     ```sql
     SELECT rp.seat_number, b.seat_layout, b.name 
     FROM trip t 
     JOIN bus b ON t.bus_id = b.id 
     LEFT JOIN reservation r ON r.trip_id = t.id AND r.status NOT IN ('CANCELLED','TIMED_OUT') AND <overlap predicate>
     LEFT JOIN reservation_passenger rp ON rp.reservation_id = r.id 
     WHERE t.id = :id
     ```

6. **DTO Assembly & Response:**
   * The service subtracts occupied seat numbers from `b.seat_layout` and constructs a complete `TripResponse` DTO (combining flat `TripCacheDto`, route stops, resolved terminal names, and bus layout).
   * **Timetable Simplicity & Performance:** Trip Search operates strictly over scheduled timetable timestamps, guaranteeing $O(1)$ Caffeine cache search speed and preventing heavy database JOINs. Operational trip delay alerts are delivered directly to affected passengers via Notifications (email/push) and live booking status updates (`GET /api/booking/reservations`).
   * Returns **`200 OK`** with `TripResponse` JSON payload.
