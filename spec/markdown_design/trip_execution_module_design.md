# Trip Execution Module Specification

## 1. Module Overview & Bounded Context
- **Package Placement:** `cz.cvut.ear.bus2holiday.module.tripexecution`
- **Controller Strategy:** `TripExecutionController.java` (`@RequestMapping("/api/trip-execution")`)
- **Primary Domain Authority:** Managing the operational lifecycle of active trips, driver trip execution, passenger QR check-ins, and trip delay tracking.

---

## 2. Trip State Machine & Database Schema

### 2.1 State Machine vs. Segment Delay Architecture
Operational status (`status`) and delay metrics are strictly decoupled:
- **`status` (Lifecycle Enum):** `SCHEDULED` $\rightarrow$ `IN_PROGRESS` $\rightarrow$ `COMPLETED` (or `CANCELLED`).
- **`final_delay_minutes` (Aggregate Metric on `trips` table):** `INT DEFAULT 0`. Stores the current final aggregate delay of the trip.
- **`trip_delays` Table (Segment History & Incremental Deltas):** Stores granular delay records per route stop segment (`id`, `trip_id`, `route_stop_id`, `delay_minutes`, `created_at`). Enables incremental delay updates (e.g., bus recovering 10 mins on highway) while preserving segment history.
- **Idempotency Guard (Zero-Delta No-Op):** If submitted `delayMinutes` for `delayedFromStopId` equals the existing recorded delay metric, `TripExecutionService` performs a no-op (skips entity mutation). PostgreSQL generates 0 WAL CDC log records, preventing Debezium from firing duplicate Kafka events or notification emails.

```sql
-- Database Schema for Trip Delays:
ALTER TABLE trips ADD COLUMN IF NOT EXISTS final_delay_minutes INT NOT NULL DEFAULT 0;
ALTER TABLE trips ADD COLUMN IF NOT EXISTS latest_delayed_from_stop_id BIGINT REFERENCES route_stops(id);

CREATE TABLE IF NOT EXISTS trip_delays (
    id BIGSERIAL PRIMARY KEY,
    trip_id BIGINT NOT NULL REFERENCES trips(id) ON DELETE CASCADE,
    route_stop_id BIGINT NOT NULL REFERENCES route_stops(id),
    delay_minutes INT NOT NULL DEFAULT 0,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT NOW()
);
```

---

## 3. REST API Endpoint Specifications

| Endpoint | Method | Role Restriction | Description |
|---|---|---|---|
| `/api/trip-execution/trips` | `GET` | `DRIVER` | Fetches assigned active & upcoming trips (`SCHEDULED`, `IN_PROGRESS`) for the currently authenticated driver (`securityUtils.getCurrentUserId()`). |
| `/api/trip-execution/trips/{tripId}/reservations` | `GET` | `DRIVER`, `ADMIN`, `SUPER_ADMIN` | Fetches reservations and passenger check-in statuses for a specific trip (`DRIVER` restricted to assigned trip: `trip.driver_id == currentUserId`). |
| `/api/trip-execution/trips/{id}/start` | `POST` | `DRIVER` | Driver initiates trip execution (`status` $\rightarrow$ `IN_PROGRESS`). Restricted to assigned driver (`trip.driver_id == currentUserId`). |
| `/api/trip-execution/check-in` | `POST` | `DRIVER` | Driver scans passenger QR code & performs boarding check-in (`is_boarded = true`). Restricted to assigned driver. |
| `/api/trip-execution/trips/{id}/delay` | `POST` | `DRIVER`, `ADMIN`, `SUPER_ADMIN` | Driver/Admin indicates trip delay (`@Valid DelayTripRequest`: `0 <= delayMinutes <= 600`, `delayedFromStopId` on trip route). Driver requires `trip.status == IN_PROGRESS` and `trip.driver_id == currentUserId`; Admin/SuperAdmin accepts `trip.status IN ('SCHEDULED', 'IN_PROGRESS')`. |
| `/api/trip-execution/trips/{id}/finish` | `POST` | `DRIVER` | Driver completes trip execution (`status` $\rightarrow$ `COMPLETED`). Restricted to assigned driver. |
| `/api/trip-execution/trips/{id}/cancel` | `POST` | `ADMIN`, `SUPER_ADMIN` | Admin cancels scheduled trip (`status` $\rightarrow$ `CANCELLED`), triggering Debezium CDC for bulk reservation cancellation & Stripe refunds. |

---

## 4. Passenger QR Check-in Specification

### 4.1 UI State & Scanning Payload
- Selecting an active terminal/stop on the driver's tablet is a **pure Client-Side UI state** in the React SPA. No DB write occurs when arriving at a terminal.
- `CheckInPassengerRequest` DTO payload: `tripId`, `passengerId`, `currentStopId`.

### 4.2 Single JOIN FETCH Pipeline
Execution is optimized using **1 SELECT (JOIN FETCH) + 1 UPDATE**:

```sql
SELECT rp FROM ReservationPassenger rp
JOIN FETCH rp.reservation r
JOIN FETCH r.trip t
WHERE rp.id = :passengerId
```

### 4.3 Validation Pipeline (Hierarchical Top-Down Order)

#### Level 1: Trip & Driver Context
1. **Trip Existence Check (`EntityNotFoundException` $\rightarrow$ `404 Not Found`):** Verify `Trip` entity was loaded from DB.
2. **Driver Assignment Check (`DriverNotAssignedToTripException` $\rightarrow$ `403 Forbidden`):** Verify `trip.getDriver().getId().equals(currentDriverUserId)`.
3. **Trip Operational State Check (`InvalidTripStateException` $\rightarrow$ `409 Conflict`):** Verify `trip.getStatus()` is `IN_PROGRESS`.

#### Level 2: Reservation Context
4. **Reservation Existence Check (`EntityNotFoundException` $\rightarrow$ `404 Not Found`):** Verify `Reservation` entity was loaded from DB.
5. **Trip Belonging Check (`TripMismatchException` $\rightarrow$ `409 Conflict`):** Verify `reservation.getTrip().getId().equals(request.getTripId())`.
6. **Reservation Payment Status Check (`InvalidReservationStateException` $\rightarrow$ `409 Conflict`):** Verify `reservation.getStatus() == ReservationStatus.CONFIRMED`.

#### Level 3: Passenger & Seat Segment Context
7. **Passenger Existence Check (`EntityNotFoundException` $\rightarrow$ `404 Not Found`):** Verify `ReservationPassenger` entity was loaded from DB.
8. **Passenger Reservation Belonging Check (`InvalidReservationStateException` $\rightarrow$ `409 Conflict`):** Verify `passenger.getReservation().getId().equals(request.getReservationId())`.
9. **Replay & Duplicate Boarding Protection (`PassengerAlreadyBoardedException` $\rightarrow$ `409 Conflict`):** Verify `passenger.isBoarded() == false`.
10. **Route Segment Validation (`OutOfSegmentBoardingException` $\rightarrow$ `400 Bad Request`):** Verify boarding stop segment using `dto.getCurrentStopId()`: if `trip.isReverse() == false`, verify `originStopOrder <= currentStopOrder < targetStopOrder`; if `trip.isReverse() == true`, verify `originStopOrder >= currentStopOrder > targetStopOrder`.

### 4.4 Exception Mapping Summary

| Exception | Cause | HTTP Response |
|---|---|---|
| `EntityNotFoundException` | Passenger, Reservation or Trip record missing | `404 Not Found` |
| `DriverNotAssignedToTripException` | Driver not assigned to this trip | `403 Forbidden` |
| `InvalidTripStateException` | Trip cancelled or completed | `409 Conflict` |
| `TripMismatchException` | Ticket belongs to a different trip | `409 Conflict` |
| `InvalidReservationStateException` | Reservation unpaid (`PENDING`), `EXPIRED` or `CANCELLED` | `409 Conflict` |
| `PassengerAlreadyBoardedException` | Passenger QR code already scanned (`is_boarded == true`) | `409 Conflict` |
| `InvalidTripTimingException` | Trip start/finish operational time is outside allowed time window | `400 Bad Request` |
| `OutOfSegmentBoardingException` | Selected stop is outside passenger route segment | `400 Bad Request` |

### 4.5 Mutation
- Sets `passenger.setBoarded(true)` and `passenger.setBoardedAt(LocalDateTime.now())`.
- Transaction commit executes: `UPDATE reservation_passenger SET is_boarded = true, boarded_at = NOW() WHERE id = :passengerId`.

---

## 5. Event-Driven Architecture (Debezium CDC + Kafka `trips` Topic)

### 5.1 Architecture & Zero Dual Write Principle
No in-memory event bus or manual Kafka publishing code is used in services.
- **Pipeline:** `PostgreSQL Transaction Commit` $\rightarrow$ `Debezium WAL CDC` $\rightarrow$ `Kafka trips topic` (`TripDelayUpdatedEvent` / `TripCancelledEvent`).
- **Delay Event Payload (`TripDelayUpdatedEvent`):** `{ tripId, delayMinutes, delayedFromStopId, updatedAt }`.

```
[PostgreSQL DB] ──(WAL Commit)──► [Debezium CDC] ──► [Kafka Topic: "trips"]
                                                                │
                                   ┌────────────────────────────┴────────────────────────────┐
                                   ▼                                                         ▼
                  [Booking Module: TripCancelledConsumer]                [Notification Module: TripDelayedConsumer]
                  (Listens to TripCancelledEvent)                        (Listens to TripDelayUpdatedEvent)
```

### 5.2 Module Consumers

#### 1. `Booking Module` (`TripCancelledConsumer`):
- Listens to `trips` topic for `status == CANCELLED`.
- Executes bulk `UPDATE reservation SET status = 'CANCELLED', cancel_reason = 'TRIP_CANCELLED_CONFIRMED' WHERE trip_id = :tripId AND status = 'CONFIRMED' AND NOT EXISTS (passenger is_boarded = true)`.
- Debezium CDC captures `reservation` table updates and publishes to `reservations` topic for Stripe payment refunds.

#### 2. `Notification Module` (`TripDelayedConsumer`):
- **Single-Event Non-Batching Processing:** Consumes single `TripDelayUpdated` event (`{ tripId, finalDelayMinutes, latestDelayedFromStopId }`) from `trips` topic.
- **Internal REST Fetch (`GET /api/booking/internal/delay-notifications?tripId={tripId}&delayedFromStopId={latestDelayedFromStopId}`):**
  - Sends internal HTTP request authenticated via System JWT Token (`ROLE_SYSTEM`).
  - Core Booking Module executes deep SQL aggregation query across `reservations`, `users`, `reservation_passengers`, `route_stops`, and `trip_delays`:
  ```sql
  SELECT 
      u.email AS user_email,
      r.booking_reference,
      u.first_name,
      rs_origin.name AS origin_terminal_name,
      td.delay_minutes AS computed_delay_for_stop,
      (r.departure_time + (td.delay_minutes || ' minutes')::interval) AS expected_departure_time
  FROM reservations r
  JOIN users u ON r.user_id = u.id
  JOIN trips t ON r.trip_id = t.id
  JOIN route_stops rs_origin ON r.origin_stop_id = rs_origin.id
  LEFT JOIN trip_delays td ON td.trip_id = r.trip_id AND td.route_stop_id = r.origin_stop_id
  WHERE r.trip_id = :tripId
    AND r.status = 'CONFIRMED'
    AND NOT EXISTS (
        SELECT 1 FROM reservation_passengers rp 
        WHERE rp.reservation_id = r.id AND rp.is_boarded = TRUE
    )
    AND (
      (t.is_reverse = FALSE AND rs_origin.stop_order >= (SELECT stop_order FROM route_stops WHERE id = :delayedFromStopId))
      OR
      (t.is_reverse = TRUE AND rs_origin.stop_order <= (SELECT stop_order FROM route_stops WHERE id = :delayedFromStopId))
    );
  ```
- **Strict Business Filtering & Reverse Route Direction:**
  1. `trip.is_reverse` handling: For forward trips (`is_reverse == false`), targets passengers with `rs_origin.stop_order >= delayedFromStopOrder`. For reverse trips (`is_reverse == true`), targets passengers with `rs_origin.stop_order <= delayedFromStopOrder`.
  2. `NOT EXISTS (rp.is_boarded = TRUE)`: Excludes the reservation entirely if any passenger in the group has already boarded.
  3. `r.status = 'CONFIRMED'`: Excludes cancelled or expired reservations.
- **Per-Passenger Delay Computation:** Calculates `computed_delay_for_stop` specifically for each passenger's origin stop (`origin_stop_id`), rather than blindly sending the aggregate `final_delay_minutes`.
- **Brevo Delivery Loop:** Iterates over returned `List<DelayNotificationPassengerResponse>` DTOs and posts personalized emails via Brevo SMTP API (`template: trip_delay_notification`). Commits offset upon batch completion.
