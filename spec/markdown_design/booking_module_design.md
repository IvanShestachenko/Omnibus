# Booking Module Specification

## 1. Module Overview & Bounded Context
- **Package Placement:** `cz.cvut.ear.bus2holiday.module.booking`
- **Controller Strategy:** `BookingController.java` (`@RequestMapping("/api/booking/reservations")`)
- **Primary Domain Authority:** Reservation creation, reservation fetching, payment processing integration, reservation cancellations, and internal delay notification DTO aggregation.

---

## 2. REST API Specifications

| Endpoint | Method | Role Restriction | Description |
|---|---|---|---|
| `/api/booking/reservations` | `POST` | `PASSENGER` | Passenger creates reservation (`201 Created` returning `ReservationResponse` JSON DTO). Validates seat availability, calculates price, acquires advisory lock, inserts reservation & passengers, and schedules 10-minute timeout. |
| `/api/booking/reservations/{id}` | `GET` | `PASSENGER`, `DRIVER`, `ADMIN`, `SUPER_ADMIN` | Fetches single reservation by ID. Restricted to reservation owner for `PASSENGER` role (`reservation.user_id == currentUserId`) and assigned driver for `DRIVER` role (`reservation.trip.driver_id == currentUserId`). Throws `403 Forbidden` if validation fails. |
| `/api/booking/reservations` | `GET` | `PASSENGER` | Passenger fetches own reservations (filtered by SecurityContext `currentUserId`). Omitting authentication or attempting query parameters by non-admins returns `403 Forbidden`. |
| `/api/booking/passengers/{passengerId}/reservations` | `GET` | `ADMIN`, `SUPER_ADMIN` | Admin fetches all reservations belonging to a specified passenger ID. |
| `/api/trip-execution/trips/{tripId}/reservations` | `GET` | `DRIVER`, `ADMIN`, `SUPER_ADMIN` | Driver or Admin fetches all reservations for a specific trip (`DRIVER` restricted to assigned trip: `trip.driver_id == currentUserId`). |
| `/api/booking/reservations/reference/{code}` | `GET` | `ADMIN`, `SUPER_ADMIN` | Admin searches single reservation by unique human-readable booking reference code string. |
| `/api/booking/reservations/{id}/cancel` | `POST` | `PASSENGER`, `ADMIN`, `SUPER_ADMIN` | Cancels confirmed reservation (`USER_INITIATED` or `ADMIN_MANUAL_CANCEL`). Checks 15-min departure window and `is_boarded == false`. |
| `/api/booking/internal/reservations/bulk?ids={reservationIds}` | `GET` | `SYSTEM` | Bulk internal System REST endpoint used by `Notification Module` to fetch aggregated notification DTOs (`Map<Long, ReservationNotificationResponse>`) for a batch of reservation IDs (`ROLE_SYSTEM`). |
| `/api/booking/internal/delay-notifications` | `GET` | `SYSTEM` | Internal System REST endpoint used by `Notification Module` to fetch filtered delay notification DTOs (`ROLE_SYSTEM`). |

---

## 3. Reservation Access Control & Explicit Endpoint Design

### 3.1 Passenger Own Reservations (`ROLE_PASSENGER`)
- **URL Path:** `GET /api/booking/reservations`
- **Security Logic:** Extracts `currentUserId` from SecurityContext (`securityUtils.getCurrentUserId()`) and returns own reservations.

### 3.2 Passenger Reservations by Admin (`ROLE_ADMIN`, `ROLE_SUPER_ADMIN`)
- **URL Path:** `GET /api/booking/passengers/{passengerId}/reservations`
- **Security Logic:** Fetches reservations for the target `passengerId`.

### 3.3 Trip Reservations by Driver / Admin (`ROLE_DRIVER`, `ROLE_ADMIN`, `ROLE_SUPER_ADMIN`)
- **URL Path:** `GET /api/trip-execution/trips/{tripId}/reservations`
- **Security Logic:**
  - For `DRIVER`: validates `trip.getDriver().getId().equals(currentUserId)` (`403 Forbidden` if mismatch).
  - For `ADMIN` / `SUPER_ADMIN`: returns all reservations for `tripId`.

### 3.4 Booking Reference Lookup (`ROLE_ADMIN`, `ROLE_SUPER_ADMIN`)
- **URL Path:** `GET /api/booking/reservations/reference/{code}`
- **Security Logic:** Direct lookup by unique booking reference code (`ROLE_ADMIN`, `ROLE_SUPER_ADMIN`).

### 3.3 Segment Delay Calculation & UI Rendering for Upcoming Reservations
When a passenger fetches their reservations (`GET /api/reservations`):
- **Database Query:** For all active/upcoming reservations (`status == CONFIRMED` and `trip.status IN ('SCHEDULED', 'IN_PROGRESS')`), the JPQL query `LEFT JOIN`s `trip_delays` matching the passenger's `origin_stop_id`.
- **DTO Attributes:** `ReservationResponse` includes segment-specific delay metrics:
  - `delayMinutesForOriginStop`: Calculated delay for the passenger's origin stop.
  - `expectedDepartureTime`: `originalDepartureTime + delayMinutesForOriginStop`.
- **UI Rendering (React SPA):** Renders a yellow badge overlay on active reservation cards:
  `Scheduled: 10:00 | Expected: 10:25 (+25 min delay at Plzen)`.
