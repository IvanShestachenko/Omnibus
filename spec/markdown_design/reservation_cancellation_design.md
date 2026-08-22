# Reservation Cancellation Architecture & Lifecycle Design

This document specifies the technical design, business constraints, state machine transitions, and notification handling for reservation cancellations within the Omnibus system.

> **Implementation note.** The deployed teaching flow intentionally improves the sequence diagrams:
> Core records the refund decision and a durable refund command in one transaction, then Debezium
> delivers that command to Payment Service. The reservation-closure consumer reconciles unfinished
> provider sessions but never creates a competing direct-refund path. Notification delivery remains
> target-state work. See `docs/OPERATIONS.md` for the executable behavior.

---

## 1. State Machine & Transition Rules

Within the reservation cancellation context, a reservation follows a lifecycle defined by `ReservationStatus`:
- Primary Path: `PENDING` $\rightarrow$ `CONFIRMED` $\rightarrow$ `CANCELLED` (or `TIMED_OUT`).
- Terminal Post-Trip Pathway: `CONFIRMED` $\rightarrow$ `COMPLETED` (if at least 1 passenger boarded) or `CONFIRMED` $\rightarrow$ `EXPIRED` (if trip finished with `is_boarded == false` for all passengers in reservation).
- Exceptional Path: `PENDING` $\rightarrow$ `CANCELLED` (bypassing `CONFIRMED` during in-flight payment settlement if the underlying trip was cancelled by carrier).

### Transition Pathways to `CANCELLED` Status:
1. **From `CONFIRMED`:**
   - Passenger manual cancellation (via SPA profile $\ge 15$ min before departure).
   - Admin manual cancellation (via Admin panel).
   - Bulk trip cancellation by carrier (`TripCancelledEvent`).
2. **From `PENDING`:**
   - **Exclusively** during `PaymentUpdated (status: COMPLETED)` event processing if the underlying trip was cancelled by carrier while the user was completing payment/3D Secure. *(Otherwise, unpaid `PENDING` reservations expire to `TIMED_OUT` via 10-minute scheduler).*

### Universal Guard Condition (`is_boarded` Check):
- **No reservation can be cancelled if any of its passengers has already boarded (`reservation_passenger.is_boarded == true`).** Once boarding is recorded by the driver, cancellation is strictly forbidden across all cancellation pathways.

---

## 2. Cancellation Reasons (`ReservationCancelReason` Enum)

The exact cause of cancellation is persisted in `reservation.cancel_reason` (`VARCHAR` / `ENUM`):

| Reason Enum | Trigger Scenario | Business Rules & Constraints | Financial & Notification Behavior |
|---|---|---|---|
| **`USER_INITIATED`** | Passenger cancels via SPA | Allowed **only for `CONFIRMED` status** AND **$\ge 15$ minutes** before departure (`boardingStop.departureTime - now >= 15 min`) AND **no passenger `is_boarded == true`**. If non-CONFIRMED, $< 15$ min, or boarded $\rightarrow$ **`409 Conflict`**. | Core writes the cancellation and any required refund command atomically. Payment Service reconciles an in-flight provider session from CDC. Notification template `cancellation_user_initiated` is target-state work. |
| **`ADMIN_MANUAL_CANCEL`** | Customer Support / Admin cancels via Admin Panel | Allowed **only for `CONFIRMED` status** (no 15-min time limit), provided **no passenger `is_boarded == true`**. If non-CONFIRMED or boarded $\rightarrow$ **`409 Conflict`**. | The same Core-owned refund outbox must be used by the future admin path. Payment Service must not issue a second direct refund. Notification template `cancellation_admin_manual` is target-state work. |
| **`TRIP_CANCELLED_CONFIRMED`** | Carrier / Admin cancels trip (`TripCancelledEvent`) | Bulk update performed **exclusively on `CONFIRMED`** reservations for that `trip_id` where **no passenger `is_boarded == true`**. | The future bulk path must create refund commands in the same transaction as the cancellations. Payment Service only executes those commands. Notification template `cancellation_trip_confirmed` is target-state work. |
| **`TRIP_CANCELLED_DURING_PAYMENT`** | Payment succeeds (`PaymentUpdated: COMPLETED`) for a cancelled trip | Evaluated when processing `PaymentUpdated (status: COMPLETED)` in Booking Module: if **`trip.status == 'CANCELLED'`**, reservation transitions from `PENDING` to `CANCELLED`. | Core records `REFUND_REQUIRED` and the durable refund command atomically. Payment Service later executes the idempotent command. Notification template `cancellation_trip_during_payment` is target-state work. |

---

## 3. Core Processing Logic (Booking Module)

All reservation management and cancellations are handled strictly inside the **Booking Module**.

### A. Manual Cancellation Endpoint (`POST /api/booking/reservations/{reservation_id}/cancel`)
A single unified endpoint protected by `@PreAuthorize("hasAnyRole('ROLE_PASSENGER', 'ROLE_ADMIN', 'ROLE_SUPER_ADMIN')")` handles both Passenger and Admin cancellations:
```java
@Transactional
public void cancelReservation(Long reservationId, UserPrincipal currentUser) {
    Reservation reservation = reservationRepository.findByIdForUpdate(reservationId)
        .orElseThrow(() -> new EntityNotFoundException("Reservation not found"));

    if (reservation.getStatus() != ReservationStatus.CONFIRMED) {
        throw new IllegalStateException("Only CONFIRMED reservations can be cancelled");
    }

    // Universal Boarding Guard Rule
    boolean anyPassengerBoarded = reservation.getPassengers().stream()
        .anyMatch(ReservationPassenger::isBoarded);
    if (anyPassengerBoarded) {
        throw new ReservationAlreadyBoardedException("Cannot cancel a reservation where passengers have already boarded"); // Mapped to 409 Conflict
    }

    if (currentUser.hasRole(Role.ADMIN) || currentUser.hasRole(Role.SUPER_ADMIN)) {
        reservation.setStatus(ReservationStatus.CANCELLED);
        reservation.setCancelReason(ReservationCancelReason.ADMIN_MANUAL_CANCEL);
    } else {
        if (!reservation.getUserId().equals(currentUser.getId())) {
            throw new AccessDeniedException("Access denied");
        }
        if (Duration.between(Instant.now(), reservation.getBoardingStopDepartureTime()).toMinutes() < 15) {
            throw new ReservationCancellationDeadlineException("Cannot cancel less than 15 minutes before departure"); // Mapped to 409 Conflict
        }
        reservation.setStatus(ReservationStatus.CANCELLED);
        reservation.setCancelReason(ReservationCancelReason.USER_INITIATED);
    }
}
```

### B. Carrier Trip Cancellation (`TripCancelledEvent` Listener)
When `TripCancelledEvent(tripId)` is received on the internal event bus:
```sql
UPDATE reservation r
SET status = 'CANCELLED', 
    cancel_reason = 'TRIP_CANCELLED_CONFIRMED', 
    updated_at = NOW() 
WHERE r.trip_id = :tripId 
  AND r.status = 'CONFIRMED'
  AND NOT EXISTS (
      SELECT 1 FROM reservation_passenger rp 
      WHERE rp.reservation_id = r.id AND rp.is_boarded = true
  );
```

### C. Payment Completion Settlement (`PaymentUpdated: COMPLETED` Consumer)
When `PaymentUpdated` (status: `COMPLETED`) CDC event is consumed by Booking Module:
1. Queries `SELECT r.status AS resStatus, t.status AS tripStatus FROM reservation r JOIN trip t ON r.trip_id = t.id WHERE r.id = :resId`.
2. **If `resStatus == 'TIMED_OUT'` (Unpaid Reservation 10-minute TTL expired prior to 3DS completion):**
   - Does **NOT** transition reservation to `CONFIRMED`. Leaves status as `TIMED_OUT`.
   - Records `REFUND_REQUIRED` and a durable refund command in the same Core transaction.
   - Payment Service's reservation-closure consumer handles only an unfinished provider session;
     the refund-command consumer remains the single refund owner.
3. **If `resStatus == 'PENDING'` AND `tripStatus == 'CANCELLED'` (Carrier cancelled trip during 3DS window):**
   - Sets `reservation.status = 'CANCELLED'` with `cancel_reason = 'TRIP_CANCELLED_DURING_PAYMENT'`.
   - Debezium CDC automatically captures this DB update and publishes `ReservationUpdated (status: CANCELLED, reason: TRIP_CANCELLED_DURING_PAYMENT)` to Kafka `reservations` topic.
   - Records `REFUND_REQUIRED` and the refund command atomically; Payment Service consumes the
     command and performs the provider refund idempotently.
4. **If `resStatus == 'PENDING'` AND `tripStatus == 'SCHEDULED'` (Normal payment success):**
   - Sets `reservation.status = 'CONFIRMED'`.

### D. Pre-Payment Early Interception (`GET api/booking/internal/reservations/{reservation_id}`)
During initial payment processing (`Process Payment`), Payment Service queries Booking Module via internal REST endpoint to retrieve reservation details (`amount`, `currency`, `status`, `userId`).

Because `PENDING` reservations are intentionally preserved in `PENDING` status during bulk trip cancellations (preventing false refund emails for unpaid bookings), this endpoint performs an early status validation joining the trip table (`JOIN trip t ON r.trip_id = t.id`):
- **If `r.status != 'PENDING'` OR `t.status == 'CANCELLED'`:** Booking Module returns **`400 Bad Request`** (or `410 Gone` if timed out), preventing Payment Service from creating a Stripe PaymentIntent.
- **Outcome:** Early-intercepts >95% of payment attempts for cancelled trips prior to engaging external Stripe APIs or charging user cards.

---

## 4. Notification Service Integration (4 Distinct Brevo Templates)

The Notification Service consumes `ReservationUpdated` fat CDC events from the Kafka `reservations` topic. 

When `status == 'CANCELLED'`, the worker inspects `event.cancel_reason` and dispatches one of 4 distinct Brevo email templates:
- **`USER_INITIATED`** $\rightarrow$ Brevo Template: `cancellation_user_initiated`
- **`ADMIN_MANUAL_CANCEL`** $\rightarrow$ Brevo Template: `cancellation_admin_manual`
- **`TRIP_CANCELLED_CONFIRMED`** $\rightarrow$ Brevo Template: `cancellation_trip_confirmed`
- **`TRIP_CANCELLED_DURING_PAYMENT`** $\rightarrow$ Brevo Template: `cancellation_trip_during_payment`
