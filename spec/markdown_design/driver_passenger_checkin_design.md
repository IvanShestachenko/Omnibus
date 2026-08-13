# Driver Passenger QR Check-in Specification

## 1. Domain Ownership & Architectural Placement
- **Bounded Context:** Belongs strictly to the **`Trip Execution Module`** (`cz.cvut.ear.bus2holiday.module.tripexecution`).
- **Controller Strategy:** Handled via `TripExecutionController.java` (`@RequestMapping("/api/trip-execution")`).
- **Security:** Endpoint restricted to assigned drivers via `@PreAuthorize("hasRole('DRIVER')")`.
- **REST Endpoint:** `PUT /api/trip-execution/check-in`
- **Request DTO:** `CheckInPassengerRequest` (`@NotNull Long tripId`, `@NotNull Long passengerId`, `@NotNull Long currentStopId`).
- **Response DTO:** `CheckInResponse` (`Long passengerId`, `String passengerName`, `String seatNumber`, `LocalDateTime boardedAt`, `String status`).

---

## 2. Driver UI & Boarding Session State Management
- **Client-Side State:** Selecting an active terminal/stop on the driver's interface is a **pure client-side UI state** in the React SPA. No separate backend request or DB state change occurs when the driver arrives at a terminal.
- **Data Preloading:** The list of route stops is pre-loaded when the driver fetches trip details (`GET /api/fleet/trips?driverId={id}&status=SCHEDULED,IN_PROGRESS`).
- **QR Scan Payload:** When scanning a passenger's QR code, the client attaches the currently selected `currentStopId` from local state to the `CheckInPassengerRequest` payload.

---

## 3. Backend Execution & Database Optimization
To prevent N+1 queries during high-frequency boarding, validation and update are executed using an optimized **1 SELECT (JOIN FETCH) + 1 UPDATE** pipeline:

```sql
-- Single JPQL JOIN FETCH executed by TripExecutionService:
SELECT rp FROM ReservationPassenger rp
JOIN FETCH rp.reservation r
JOIN FETCH r.trip t
WHERE rp.id = :passengerId
```

### 3.1 Backend Validation Pipeline (`TripExecutionService.java`)
1. **Trip Belonging Check (Trip Mismatch Protection):** Verify `reservation.getTrip().getId().equals(request.getTripId())`. *(If passenger presents ticket for a different trip $\rightarrow$ throws `TripMismatchException` $\rightarrow$ `409 Conflict`)*.
2. **Driver Assignment Check:** Verify `trip.getDriver().getId().equals(currentDriverUserId)`. *(If driver is not assigned to this trip $\rightarrow$ throws `AccessDeniedException` $\rightarrow$ `403 Forbidden`)*.
3. **Trip Operational State Check:** Verify `trip.getStatus()` is `BOARDING` or `IN_PROGRESS`. *(If trip cancelled or finished $\rightarrow$ throws `InvalidTripStateException` $\rightarrow$ `409 Conflict`)*.
4. **Reservation Payment Status Check:** Verify `reservation.getStatus() == ReservationStatus.CONFIRMED`. *(If unpaid or cancelled $\rightarrow$ throws `InvalidReservationStateException` $\rightarrow$ `409 Conflict`)*.
5. **Replay & Duplicate Boarding Protection:** Verify `passenger.isBoarded() == false`. *(If scanned twice $\rightarrow$ throws `PassengerAlreadyBoardedException` $\rightarrow$ `409 Conflict`)*.
6. **Route Segment Validation:** Verify `originStopOrder <= currentStopOrder < targetStopOrder`. *(If passenger boards at wrong stop $\rightarrow$ throws `InvalidBoardingStopException` $\rightarrow$ `400 Bad Request`)*.

---

## 4. Exception Mapping Summary

| Exception | Cause | HTTP Response |
|---|---|---|
| `TripMismatchException` | Ticket belongs to a different trip | `409 Conflict` |
| `AccessDeniedException` | Driver not assigned to this trip | `403 Forbidden` |
| `EntityNotFoundException` | Passenger or Trip record missing | `404 Not Found` |
| `InvalidTripStateException` | Trip cancelled or completed | `409 Conflict` |
| `InvalidReservationStateException` | Reservation unpaid (`PENDING`), `EXPIRED` or `CANCELLED` | `409 Conflict` |
| `PassengerAlreadyBoardedException` | Passenger QR code already scanned (`is_boarded == true`) | `409 Conflict` |
| `InvalidBoardingStopException` | Selected stop is outside passenger's origin-destination segment | `400 Bad Request` |

### 3.2 State Mutation
- Set `passenger.setBoarded(true)` and `passenger.setBoardedAt(LocalDateTime.now())`.
- Transaction commit executes: `UPDATE reservation_passenger SET is_boarded = true, boarded_at = NOW() WHERE id = :passengerId`.
- Returns `200 OK` with `CheckInResponse`.
