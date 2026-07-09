# Payment Processing Sequence & Microservice Design

This document details the sequence flow and internal architecture of the Payment Microservice, integrating with Stripe, Kafka, the Booking Module, and the Notification Service.

---

## 1. Sequence Diagrams: Payment Processing Phases

To maximize readability and prevent crossing lines across unrelated services, the overall payment flow is split into three distinct, decoupled phases:

#### 1.1 Phase 0: Unpaid Reservation Expiration (Booking Module TTL)
To prevent seat locking indefinitely, unpaid reservations (which are created in `PENDING` status) are transitioned to `TIMED_OUT` status 10 minutes after creation. To keep the architecture clean and protect against seat-blocking attacks, the timer **never pauses** during the payment flow:
1. **Dynamic Task Registration**: On reservation creation, the Booking Service dynamically registers a task in the `TaskScheduler` to fire exactly 10 minutes later.
2. **Hard Timeout**: The user has a total budget of 10 minutes to complete the checkout (including seat selection, entering details, and approving bank confirmation/3D Secure). The timer ticks down continuously.
3. **Cancellation on Success**: If payment succeeds (status: `SUCCESS`), the Booking Service consumes the event from Kafka and cancels the timer permanently (see Phase 2).
4. **Auto-Refund on Late Payment**: If the payment is confirmed after the 10-minute window has expired, the Booking Module consumes the `SUCCESS` event, detects that the reservation is already `TIMED_OUT`, and triggers a compensating transaction (Auto-Refund) (see Section 3.8).
5. **Execution & Double-Check**: When the timer fires, the task queries the database, checks if the reservation status is still `PENDING`, and if so, updates the reservation status to `TIMED_OUT` (releasing the seats).

```mermaid
sequenceDiagram
    autonumber
    participant Sched as TaskScheduler (Booking)
    participant BM as Booking Module
    participant CDB as Postgres Core DB

    Note over Sched, CDB: Phase 0: Reservation TTL Expiration (10-minute timeout fires)
    Sched->>BM: Trigger deletion task (reservationId)
    BM->>CDB: SELECT reservation, check if status is still PENDING
    alt Status is PENDING
        BM->>CDB: UPDATE reservation SET status = TIMED_OUT
    else Status is CONFIRMED / Already Processed
        Note over BM: Do nothing (already paid or processed)
    end
```

---

### 1.2 Phase 1: Synchronous Payment Authorization (Core Flow)
This phase covers the user initiating the payment, securing card tokens directly from Stripe via Stripe Elements (maintaining PCI DSS compliance), and making the synchronous payment call. The Payment Service synchronously validates the reservation details by querying the Booking Module via a secure internal REST endpoint.

```mermaid
sequenceDiagram
    autonumber
    actor Client as React Client
    participant Stripe as Stripe Gateway
    participant GW as API Gateway
    participant PM as Payment Service
    participant BM as Booking Module
    participant PDB as Payment DB
    participant K_Pay as Kafka Payments

    Note over Client, K_Pay: Phase 1: Synchronous Payment Authorization
    Client->>Stripe: Tokenize card details (inside secure iframe via JS SDK)
    Stripe-->>Client: Return paymentMethodId (pm_12345)
    
    Client->>GW: POST /api/v1/payments (reservationId, paymentMethodId)
    GW->>PM: POST /api/v1/payments (reservationId, paymentMethodId)
    activate PM
    
    %% Synchronous Internal REST Validation
    PM->>BM: GET /api/v1/internal/reservations/{reservationId} (Internal API Key Auth)
    BM-->>PM: Return Reservation details (amount, currency, userId, status)
    
    Note over PM: If Reservation not found or status is not PENDING, exit immediately (Return 404 Not Found)
    Note over PM: If userId mismatch, exit immediately (Return 403 / 404)

    PM->>PDB: Insert payment record (status: PENDING)
    
    PM->>Stripe: POST /v1/payment_intents (amount, payment_method = pm_12345, Idempotency-Key)
    Stripe-->>PM: HTTP 200 (status: succeeded/failed, transactionId)
    
    alt Payment Failed (Stripe returns error)
        PM->>PDB: Update status to FAILED, log error
        PM-->>GW: HTTP 402 Payment Required (Failure details)
        GW-->>Client: HTTP 402 Payment Required (Failure details)
    else Payment Succeeded
        PM->>PDB: Update status to SUCCESS, save transactionId
        
        %% Asynchronous CDC trigger via Debezium
        PDB-->>K_Pay: WAL CDC (Debezium): Publish PaymentUpdated (reservationId, paymentId, status: SUCCESS)
        
        PM-->>GW: HTTP 200 OK (Payment status: SUCCESS)
        deactivate PM
        GW-->>Client: HTTP 200 OK (Payment status: SUCCESS)
    end
```

#### 1.2.1 Alternative Scenarios & Validation Strategies
To keep the diagram above readable and prevent nesting complex conditional logic, the core validation failure paths and their respective exit strategies are detailed below:

| Alternative Scenario | Trigger Condition | Exit Strategy / System Behavior | HTTP Status Returned |
| :--- | :--- | :--- | :--- |
| **1. Reservation Already Timed Out** | The internal GET call to the Booking Module returns the reservation with status `TIMED_OUT` (meaning the scheduler has already timed it out). | Abort payment immediately. Do not charge the card. Do not insert a payment record in `payments`. | `400 Bad Request` (or `410 Gone`) |
| **2. Reservation Ownership Mismatch** | The authenticated user ID (JWT) does not match the `userId` returned by the Booking Module. | Abort execution immediately. Avoid any DB writes to prevent unauthorized payments. | `403 Forbidden` (or `404 Not Found` to prevent scanning) |
| **3. Invalid Payment Method (Stripe Error)** | Stripe's API returns an explicit error (e.g. insufficient funds, expired card). | Transition local payment status to `FAILED` in `payments`, record the Stripe error message, and return fast failure feedback. | `402 Payment Required` (with error details) |
| **4. Stripe Gateway Timeout** | Stripe's server doesn't respond within the strict HTTP connection/read timeout (10 seconds). | Keep the payment status as `PENDING` (since a charge may have been initiated but not confirmed). Avoid updating to FAILED. Return a pending status indicating status is currently unknown; the background worker will reconcile this later. | `202 Accepted` (or `504 Gateway Timeout` with poll state) |

---

### 1.3 Phase 2: Asynchronous Booking Confirmation & Notifications
This phase acts on the success of the payment. The Booking Service consumes the event to officially confirm the reservation, and then Debezium streams a confirmation event to trigger the Notification Service for invoice generation and email dispatch.

```mermaid
sequenceDiagram
    autonumber
    participant K_Pay as Kafka Payments
    participant BM as Booking Module
    participant Sched as TaskScheduler (Booking)
    participant CDB as Postgres Core DB
    participant K_Notif as Kafka Notifications
    participant NS as Notification Service
    participant SMTP as SMTP Mail Server
    actor User as Email User

    Note over K_Pay, User: Phase 2: Asynchronous Booking Confirmation & Notifications
    K_Pay->>BM: Consume: PaymentSucceeded Event
    activate BM
    BM->>Sched: Cancel scheduled deletion task (reservationId)
    BM->>CDB: Update Reservation status to CONFIRMED
    CDB-->>BM: DB confirmation
    
    %% Asynchronous CDC trigger via Debezium
    CDB-->>K_Notif: WAL CDC (Debezium): Publish ReservationConfirmed (reservationDetails, customerEmail)
    deactivate BM
    
    K_Notif->>NS: Consume: ReservationConfirmed Event
    activate NS
    NS->>NS: Generate PDF Invoice/Ticket
    NS->>SMTP: Send Email with PDF attachment
    SMTP-->>User: Deliver email to inbox
    deactivate NS
```

---

## 2. Internal Architecture of the Payment Microservice

To handle this cleanly, the Payment Microservice must be structured into clear layers with dedicated responsibilities.

### 2.1 Database Schema (`Payment service schema`)
The Payment Service has its own isolated schema. It only stores transaction records related to payments, keeping the database footprint lightweight.

#### Architectural Rationale: Schema Separation & Synchronous Validation
To authorize a transaction via Stripe and validate ownership, the Payment Service must access the reservation's **amount**, **currency**, **user_id**, and **status**.
1. **Schema Isolation**: Services must never share databases or perform cross-schema queries, as this introduces tight database-level coupling.
2. **Synchronous REST Validation (Selected Solution)**: 
   - Instead of replicating reservation tables asynchronously (which introduces eventual consistency lag, data duplication, and complex polling), the Payment Service queries the Booking Module synchronously via a secure internal REST API: `GET /api/v1/internal/reservations/{id}`.
   - Because they run in the same local network / API Gateway context, this call takes < 10ms. 
   - This guarantees **Strong Consistency** and completely eliminates race conditions, CDC lag, and retry loops during payment authorization.

```sql
CREATE TABLE payments (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    reservation_id UUID NOT NULL, -- The reservation ID being paid for (validated via REST)
    amount NUMERIC(10, 2) NOT NULL,
    currency VARCHAR(3) NOT NULL,
    status VARCHAR(20) NOT NULL, -- PENDING, SUCCESS, FAILED
    payment_method_id VARCHAR(100), -- Stripe payment method token reference
    external_transaction_id VARCHAR(100), -- Stripe PaymentIntent ID
    error_message TEXT,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP
);

-- PostgreSQL Partial Unique Index:
-- Ensures at most ONE active/successful payment exists for a reservation.
-- Allows multiple FAILED records for auditing, but prevents concurrent double payments
-- and prevents paying for an already-paid reservation.
CREATE UNIQUE INDEX idx_payments_active_reservation 
ON payments(reservation_id) 
WHERE status IN ('PENDING', 'SUCCESS');
```


### 2.2 Application Components
```
[Client/API Gateway]
       │
       ▼ (HTTP POST)
┌────────────────────────────────────────────────────────┐
│ Payment Service Container                              │
│                                                        │
│  ┌──────────────────────┐                              │
│  │  PaymentController   │                              │
│  └──────────┬───────────┘                              │
│             │                                          │
│             ▼                                          │
│  ┌──────────────────────┐                              │
│  │    PaymentService    │                              │
│  └────┬───────────┬────┘                              │
│       │           │                                   │
│       ▼           ▼                                   │
│  ┌──────────┐ ┌───────────────┐                       │
│  │PaymentRepository│StripeClient│                      │
│  └────┬─────┘ └───────┬───────┘                       │
└───────┼───────────────┼───────────────────────────────┘
        │               │ (HTTP API Call)
        ▼ (JDBC)        ▼
   [Postgres DB]    [Stripe API]
```

1. **`PaymentController`**: Exposes the REST API endpoint `/api/v1/payments`. Receives client request data, maps request DTO to service calls, and translates success/error states to appropriate HTTP responses.
2. **`PaymentService`**: Orchestrates the payment processing logic. It coordinates database operations and the external Stripe client.
   - Receives the client's payment request containing `reservationId` and `paymentMethodId`.
   - **Chronological Processing Flow**:
     1. **Fetch & Validate Reservation (Internal GET)**: Queries the Booking Module via a secure REST call: `GET /api/v1/internal/reservations/{reservationId}`. If the Booking Module returns `404 Not Found` (non-existent ID), throws `EntityNotFoundException` (returning 404 to client).
     2. **Validate State & Ownership**: Verifies that the reservation status is `PENDING`. If the reservation status is `TIMED_OUT`, throws `ReservationExpiredException` (returning 400 Bad Request or 410 Gone to client). Extracts the authenticated user's ID from the security context (JWT) and validates it against the `userId` returned from the Booking Module. If they don't match, throws `AccessDeniedException` (returns 403/404).
     3. **Insert Pending Payment (INSERT)**: Saves a new payment record in the `payments` table with `status: PENDING`, populating it with the validated `amount` and `currency`. The database write enforces the partial unique index constraint to prevent concurrent double-charging.
     4. **Execute External Charge**: Passes the retrieved `amount` and `currency` along with the client's `paymentMethodId` to `StripeClient` to request payment intent authorization.
     5. **Commit Final Status**: Updates the local `payments` record status to `SUCCESS` (storing Stripe's transaction ID) or `FAILED` (storing error message). This database commit triggers CDC via Debezium.
3. **`PaymentRepository`**: Interacts with the `payments` table. Lives in the Infrastructure layer.
4. **`StripeClient`**: An HTTP/REST client wrapping Stripe's JDK or direct HTTP endpoints. Logically, it is a peer to `PaymentRepository` — it lives in the Infrastructure layer as an Outbound Port/Adapter, and is called directly by the `PaymentService` orchestrator.

### 2.3 Internal REST Endpoint (Booking Module / Core Backend)
To allow the Payment Service to validate reservations securely, the Core Backend exposes a private REST endpoint:
- **URL**: `GET /api/v1/internal/reservations/{reservationId}`
- **Security**: Access is restricted using a pre-shared secret key passed in the header: `X-Internal-Token: ${INTERNAL_API_SECRET}`. The endpoint is blocked from public internet traffic at the API Gateway level.
- **Response Format (`200 OK`)**:
  ```json
  {
    "id": "a90f12c3-1224-4d89-bc8a-78f9e123fd30",
    "amount": 150.00,
    "currency": "CZK",
    "userId": "d3b9b47e-8557-410a-8bf8-d3e9c123fd30",
    "status": "PENDING"
  }
  ```
- **Error Response (`404 Not Found`)**: Returned if the reservation ID does not exist in the system (protects against guessing invalid IDs).
- **Error Response (`400 Bad Request` or `410 Gone`)**: Returned if the reservation exists but its status is `TIMED_OUT`.

---

## 3. Important Implementation Gotchas & Solutions

### 3.1 Idempotency (Preventing Double Charging)
If a user double-clicks the "Pay" button or experiences network glitches, you must absolutely prevent multiple requests from charging their card twice:
- **Client Side**: Disable the payment submit button upon click.
- **Microservice Side**: 
  - Create a database record with `status: PENDING` before sending any request to Stripe.
  - Rely on the **PostgreSQL Partial Unique Index** (`idx_payments_active_reservation`). If a row with the same `reservation_id` and status `PENDING` or `SUCCESS` already exists, the database transaction will fail immediately, preventing concurrent duplicate charges.
  - Use **Stripe Idempotency Keys** (`Idempotency-Key` header) with the `reservation_id`. Stripe guarantees that even if we send the request twice, it will charge the card exactly once and return the cached response for the second call.

### 3.2 Dual Write Problem (Database vs. Kafka)
What happens if the payment succeeds in Stripe, you write `SUCCESS` to your database, but the network fails and you can't publish to Kafka? The user will be charged, but their booking will remain in `PENDING` state.
- **Solution - Direct CDC (Debezium)**:
  Instead of having the microservice code write to the database and then try to manually publish to Kafka (which can fail and cause data inconsistency), the microservice ONLY writes to the database. Since Debezium reads the database WAL (Write-Ahead Log) directly, the database commit itself acts as the single source of truth. Once the transaction commits, Debezium guarantees that the change will be captured and streamed to Kafka, solving the Dual Write problem at the database/infrastructure level without any extra code or tables.

### 3.3 Handling Timeouts
If the request to Stripe times out, the client shouldn't hang forever.
- Set strict HTTP connection and read timeouts on the `StripeClient` (e.g., 10 seconds).
- If a timeout occurs, keep the status as `PENDING` (or a new status like `UNKNOWN`), and return a pending or retry state to the client.
- Run a background reconciliation worker in the Payment Microservice that queries Stripe's API by the idempotency key/reservation ID to resolve the true status of any `PENDING` payments older than 5 minutes.

### 3.4 PCI DSS Security Compliance (Stripe Elements Flow)
We never collect, store, or transmit raw credit card details (card number, CVV) through our бэкенд. Doing so would put us in scope for extremely strict PCI DSS compliance audits.
- **Frontend Flow:** The React Frontend embeds **Stripe Elements** (secure iframes hosted by Stripe).
- **Tokenization:** When the user types their card details, they type directly into Stripe's frame. The Stripe React SDK tokenizes these details and returns a secure `paymentMethodId` (e.g., `pm_12345`) to our React Frontend.
- **Backend Flow:** Our React Frontend sends only the `paymentMethodId` and `reservationId` to our бэкенд.
- **Charge:** The `PaymentService` invokes `StripeClient` passing this token, meaning our servers never see the raw credit card number.

### 3.5 Handling Race Conditions (Fast Client vs. Kafka Sync Lag)
Because the `ReservationCreated` event is processed asynchronously, there is a theoretical race condition where the client submits a payment request before the Payment Service has finished replicating the reservation details in the Payment DB.
- **Solution - Frontend Initialization Verification**:
  Instead of implementing complex, blocking sleep-retry loops in the backend during payment processing, we solve the sync lag on page load. When the checkout component mounts, it shows a secure loading state and polls the Payment GET endpoint (see Section 8.1). Once it resolves, the payment form is rendered. This guarantees that when the user submits their payment (`POST /api/v1/payments`), the reservation is **already replicated** in the Payment DB. The backend payment processor can query the DB immediately without any retry loops.

### 3.6 Security & Reservation Ownership Validation
To prevent fraudulent requests (e.g., user A attempting to pay for user B's reservation by guess-probing reservation IDs), we enforce ownership verification at the service level:
- **Authenticated Identity**: The `PaymentController` and `PaymentService` retrieve the authenticated user's ID (`userId`) from the current security context (typically parsed from the JWT authentication token by Spring Security).
- **Comparison Check**: We fetch the reservation metadata from our local `replicated_reservations` replica and verify that `replicated_reservations.user_id` matches the authenticated `userId`.
- **Rejection Policy**: If the IDs do not match, the system rejects the transaction. For enhanced security, we can return either `403 Forbidden` or `404 Not Found` (to avoid confirming the existence of a valid reservation ID to unauthorized third parties).
- **No Redundant User Lookup (Schema Isolation)**: Unlike the Booking Service which queries the `users` table directly to verify if a user exists, the Payment Service does not query the user DB. Such a query would violate the schema boundary constraint. Additionally, it is functionally redundant: verifying that the reservation exists locally and that its owner (`user_id`) matches the authenticated security context is sufficient to prove the user's validity for this transaction.
- **GET & Validation Call Optimization**: To minimize database round-trips before triggering the payment gateway:
  1. We execute a single `GET` query to fetch the entire `replicated_reservations` entity.
  2. We run the authorization validations on that loaded entity.
  3. We then extract its cached `amount` and `currency` attributes to configure the new `payments` record (`PENDING` state) and supply the parameters for the subsequent Stripe API charge request.
  This consolidation eliminates extra database read queries.

### 3.7 Concurrency, Security, & Seat-Locking Trade-offs
Designing the reservation-payment lifecycle involves balancing security, user experience, and transaction consistency:
1. **Dynamic Timer Extension Vulnerability**: Resetting or extending the 10-minute timer on every payment request creates an inventory denial-of-service vulnerability. Competitors or malicious users could repeatedly call the payment endpoint every 9 minutes to lock bus seats indefinitely without ever paying.
2. **Locking Seats on CONFIRMED vs. PENDING Status**: 
   - *If seats are locked only on payment confirmation*: Multiple users can attempt to pay for the same seats simultaneously. The first payment to confirm gets the seat; subsequent confirmed payments fail to book, generating massive refunds and terrible user experience.
   - *If seats are locked on PENDING status (Selected Solution)*: The user is guaranteed that their selected seats are secured for 10 minutes while checking out. This ensures clean UX, but introduces the risk of orphan payments if the booking expires before confirmation.
3. **Core Concurrency Issue (Monolith vs. Microservice)**: This race condition is a fundamental **asynchronous thread concurrency issue** that exists even in a single monolith. When a user pays at the very end of the window (e.g. 9m 59s), the HTTP thread processing the Stripe gateway response runs in parallel with the background scheduler thread executing the timeout. At 10m 00s, the scheduler sees the reservation is still unpaid and transitions it to `TIMED_OUT` status. If Stripe confirmation arrives slightly later, we get an orphan payment.
   - **Selected Trade-Off (No Pausing + Auto-Refund)**: To keep the distributed architecture simple, reliable, and completely immune to seat-blocking / resource-locking attacks (where malicious users could indefinitely hold seats by repeatedly simulating payments to trigger pauses), we choose **not** to pause the timer. 
   - **Business and Financial Justification**: A 10-minute window is a generous time budget for legitimate users (payment usually takes under 1 minute, including 3D Secure push approval). If a payment succeeds after the 10-minute window, the Booking Module automatically handles the refund via a compensating transaction (see Section 3.8). While this may occasionally lose processing fees on late payments, it ensures absolute simplicity, prevents seat hoarding, and keeps the microservice boundary clean.
4. **Ticket Hoarding & Inventory Abuse**: If an attacker attempts to lock seats indefinitely by letting a reservation expire and immediately creating a new one (using a script to re-lock the same seats every 15 minutes), the system implements four defense-in-depth measures:
   - **Rate Limiting**: Apply IP-based and User-based rate limits on the `/api/v1/reservations` endpoint (e.g. max 3 pending reservations per user at one time, max 5 creations per hour). Exceeding this returns `429 Too Many Requests`.
   - **Abuse Thresholds**: Maintain a counter of expired bookings per user profile. If a user accumulates 3 consecutive expired reservations within 24 hours, they are temporarily blocked from locking seats, forcing them to book and pay in a single atomic transaction.
   - **CAPTCHA Verification**: Require a quick CAPTCHA verification (e.g. Cloudflare Turnstile) on the frontend when submitting a new seat lock, preventing headless scripting tools from automating the re-lock loop.
   - **Release Jitter**: When a reservation is marked as `TIMED_OUT`, do not release the seats immediately at a predictable second. The scheduler can introduce a randomized release delay (jitter) of 0 to 60 seconds, breaking the timing synchronization of script-based competitors and giving real users a fair window to secure the seats.

### 3.8 Handling Late/Orphan Payments (Automatic Refund)
Since the `TIMED_OUT` state represents released seats and cannot be transitioned back to `CONFIRMED` without risking double-booking, the system implements a **Compensating Transaction (Auto-Refund)** pattern to guarantee financial consistency if a `PaymentSucceeded` event arrives for a timed-out reservation:

```mermaid
sequenceDiagram
    autonumber
    participant K_Pay as Kafka Payments
    participant BM as Booking Module
    participant K_Refund as Kafka Refunds
    participant PM as Payment Service
    participant Stripe as Stripe Gateway
    participant NS as Notification Service

    K_Pay->>BM: Consume: PaymentSucceeded (reservationId, amount, paymentId, externalTransactionId)
    BM->>BM: DB Lookup: findById(reservationId) -> returns status TIMED_OUT
    Note over BM: Reservation is TIMED_OUT (seats already released).<br/>Trigger auto-refund.
    BM-->>K_Refund: Publish: PaymentRefundRequired (reservationId, paymentId, externalTransactionId, amount)
    
    K_Refund->>PM: Consume: PaymentRefundRequired Event
    PM->>Stripe: POST /v1/refunds (paymentIntentId, amount)
    Stripe-->>PM: Return Refund success
    PM->>PM: Update DB (payments) status to REFUNDED
    
    PM-->>K_Refund: Publish: PaymentRefunded (customerId, amount)
    K_Refund->>NS: Consume: PaymentRefunded Event
    NS->>NS: Send email: "Reservation timed out. Money has been automatically refunded."
```

#### Verification and Safety Measures:
1. **Fetch Double-Check**: The Booking Module's message consumer always checks the DB first. If the reservation status is `TIMED_OUT` (or missing), it skips confirmation and immediately fires the `PaymentRefundRequired` event.
2. **Idempotent Refund**: The refund event includes the `externalTransactionId` (Stripe PaymentIntent ID) and the `paymentId`. The Payment Service enforces idempotency to prevent duplicate refund calls to Stripe.
3. **Financial Audit**: The local `payments` record in the Payment DB updates to `REFUNDED` status, ensuring clean accounting and tracking of expired orders.

---

## 4. Event Consumption and CDC Architecture

### 4.1 How Event Consumption is Structured in Microservices
Yes, you are 100% correct! In event-driven services, the component that receives Kafka messages acts exactly like a **Controller**, just handling **events** instead of HTTP requests.

In Java/Spring Boot (which fits your project's Maven configuration), this is called a **Message Listener** or **Message Consumer**. 

Here is how the architecture maps:
* **HTTP:** `Client Request ➔ HTTP Controller ➔ Application Service ➔ Database`
* **Event:** `Kafka Message ➔ Event Listener (Controller) ➔ Application Service ➔ Database`

#### Message Listener Architecture & Port Placement:
The Kafka consumer acts as an event entry-point controller for the Booking Module:
* **Location**: `booking.infrastructure.messaging.PaymentEventListener`
* **Execution Flow**: Annotating a class method with `@KafkaListener(topics = "payments-topic")` registers it as an event consumer. Upon consuming a successful payment event, it extracts the `reservationId`, invokes `bookingService.confirmReservation(reservationId)` (Application Service), and commits the offset manually (`ack.acknowledge()`) only after database processing completes successfully to maintain strict exactly-once semantics.

### 4.2 Direct Table CDC with Fat Events (Recommended Simple Architecture)

You are 100% correct. If we are publishing **Fat Events** (events containing the entire post-change state of the database record), we do not need any intermediate event routers or mapping logic!

By default, Debezium publishes a nested CDC envelope (with metadata, `before` state, `op` code, etc.). However, we can use a built-in Debezium **Single Message Transformation (SMT)** called `ExtractNewRecordState` to unwrap this envelope.

This allows Debezium to publish a **clean, flat JSON representing the database row** directly to the Kafka topic.

#### 1. Architecture Flow
```
┌────────────────────────────────────────────────────────┐
│ Payment Service DB (payments)                          │
│   (Only Business Entities - No utility tables!)        │
└─────────┬──────────────────────────────────────────────┘
          │ (Postgres WAL)
          ▼
┌──────────────────┐
│ Debezium Connect │ ➔ Configuration: ExtractNewRecordState SMT
└─────────┬────────┘
          │ (Publishes Flat "Fat Event" directly)
          ▼
┌────────────────────────┐
│ public.payments.topic  │
└─────────┬──────────────┘
          │
          ▼ (Consumes JSON payload directly)
┌────────────────────────┐
│ Booking Module         │
└────────────────────────┘
```

#### 2. How the "Fat Event" Payload Looks
When a payment is successfully processed and the row is updated in Postgres, Debezium extracts the `after` block and publishes this flat JSON:

```json
{
  "id": "c3b9b47e-8557-410a-8bf8-d3e9c123fd30",
  "reservation_id": "a90f12c3-1224-4d89-bc8a-78f9e123fd30",
  "amount": 150.00,
  "currency": "USD",
  "status": "SUCCESS",
  "external_transaction_id": "ch_3Mv8xK2eZvKYlo2C",
  "created_at": 1782390123000,
  "updated_at": 1782390125000
}
```

#### 3. Debezium SMT Configuration
To get this clean, flat JSON structure, you configure the Debezium Postgres connector with these lines:

```properties
transforms=unwrap
transforms.unwrap.type=io.debezium.transforms.ExtractNewRecordState
transforms.unwrap.drop.tombstones=true
transforms.unwrap.delete.handling.mode=rewrite
```

### 4.3 Dynamic Task Scheduler for TTL Enforcement (Booking Module)
To support deleting unpaid reservations exactly 10 minutes after creation across a scaled cluster of microservice containers (e.g., 5 instances), the Booking Module implements a distributed, event-driven task scheduler backed by **Redis (Redisson)**.

#### 1. Implementation Mechanics (Distributed Redisson ZSET)
We absolutely **do not** use local in-memory schedulers (like Spring `TaskScheduler` backed by `ConcurrentHashMap`), because in a clustered environment, tasks scheduled on instance A cannot be cancelled or acknowledged by instance B, and a container restart would wipe all active timers.

Instead, we use **Redisson** (`RScheduledExecutorService`). 
Under the hood, Redisson serializes the task and stores it in a **Redis Sorted Set (ZSET)**. The score in the ZSET is the epoch timestamp representing the target execution time (now + 10 minutes).
* **High Efficiency**: The JVM containers use a hybrid pub/sub + local timer mechanism. They do not actively poll Redis with loops; they sleep until the exact millisecond the next task is due, only waking up early if notified of queue updates via a Redis Pub/Sub channel.
* **Exactly-Once Execution**: When a task's timer expires, all containers attempt to fetch it. Redisson executes an atomic Lua script in the single-threaded Redis engine. The first container's script removes the task from the ZSET and returns it for execution. The other containers' scripts return `null`, and they go back to sleep.

#### 2. Domain-Driven Design (DDD) Package Structure
To maintain Clean Architecture boundaries, layers are isolated inside the Booking Module (`booking` feature package):

```text
cz.cvut.ear.bus2holiday.booking/             <-- Booking Module root package
│
├── domain/                                  <-- Domain Layer (Entities, Value Objects)
│     ├── Reservation.java
│     ├── ReservationPassenger.java
│     └── enums/ReservationStatus.java
│
├── application/                             <-- Application Layer (Business Use Cases & Ports)
│     ├── ReservationService.java            <-- Application Service
│     └── ports/                             
│           └── out/ReservationExpiryScheduler.java <-- Outbound Port (Interface)
│
├── infrastructure/                          <-- Infrastructure Layer (Adapters)
│     ├── persistence/                       
│     │     └── ReservationRepository.java   <-- Database Adapter
│     └── scheduler/                         
│           ├── ReservationExpirySchedulerImpl.java <-- Outbound Adapter (Redisson Scheduler)
│           └── ExpiryTask.java              <-- Serialized Distributed Task (Redis Adapter)
│
└── presentation/                            <-- Presentation Layer (Inbound Adapters)
      ├── ReservationController.java         <-- Inbound Controller (Public REST API)
      └── InternalReservationController.java <-- Inbound Controller (Internal REST API for Notifications)
```

#### 3. Component Architecture & Workflow Details
* **Outbound Port (`ReservationExpiryScheduler`)**: Declared in the `application` layer. Exposes `scheduleTimeout(Long reservationId)` and `cancelTimeout(Long reservationId)` interfaces, keeping core business logic decoupled from third-party libraries.
* **Outbound Adapter (`ReservationExpirySchedulerImpl`)**: Declared in the `infrastructure` layer. It implements the Port interface, injects `RedissonClient`, and schedules `ExpiryTask` inside the Redis ZSET queue.
* **Distributed Task (`ExpiryTask`)**: A `Serializable` task stored in Redis ZSET. When the 10-minute timer expires, the executing container deserializes the task, obtains `ReservationService` via a Spring utility (`SpringContextHelper.getBean()`), and triggers `cancelReservationIfUnpaid(reservationId)`.
* **Stateless Cancellation (Double-Check)**: To avoid the overhead of looking up and cancelling tasks in a distributed Redis set upon successful payment, `cancelTimeout` is a no-op. Instead, we let the task execute, and inside `cancelReservationIfUnpaid`, the service queries the database: if status is `PENDING`, it cancels the booking; if already `CONFIRMED` (paid), it does nothing.
* **Internal Data Aggregation (API Enrichment)**: To avoid "chatty API" patterns with multiple roundtrips, the `presentation` layer exposes `InternalReservationController` (`GET /api/internal/notifications/reservations/{reservation_id}`). This endpoint executes a single database transaction joining `Reservation`, `ReservationPassenger`, and `User` (from the local Auth Bounded Context), returning a fully enriched JSON payload containing the user's email, trip stops, and passenger list directly to the `Notification Worker`.

#### 4. Data Aggregation & Persistence Mechanics
To keep the codebase lean and preserve DDD aggregate boundaries without creating redundant database repositories or query services:
* **Aggregate Root Pattern**: The `Reservation` entity acts as the aggregate root for the Booking module. Downstream data (like `ReservationPassenger` entities) are accessed strictly through the `Reservation` aggregate. Therefore, we do not define separate passenger repositories; all queries are routed through `ReservationRepository`.
* **Single-Query Optimization (JOIN FETCH)**: The repository uses a custom JPQL query mapping (`JOIN FETCH r.passengers JOIN FETCH r.user`) to fetch the reservation, its passengers, and the booking owner in a single database transaction. This eliminates N+1 query problems and reduces database lookup time to less than 1ms.
* **Service Composition**: The existing `ReservationService` exposes a dedicated query method that executes this JOIN FETCH query, maps the resulting entities to a flat, serializable `ReservationNotificationDto`, and returns it. This encapsulates all mapping logic within the Application layer.

#### 5. Resilience Against JVM Restarts
Because tasks are stored centrally and persistently in Redis, **container restarts do not clear or lose scheduled tasks**:
* **Persistence**: Redis acts as the persistent store. If all JVM instances go down, the tasks remain in Redis.
* **Auto-Recovery**: As soon as at least one JVM instance boots back up, it will connect to Redis, see any expired tasks in ZSET, and immediately execute them. No startup database scanning or manual rescheduling code is needed in Spring Boot.
* **High Availability**: If an instance crashes mid-execution, Redisson returns the task to the queue after a timeout to be executed by another healthy instance.

#### 6. DDD & Layered Architecture Alignment
* **Layer Allocation**: The Redisson client acts as an **Outbound Driving Adapter** for task persistence and an **Inbound Driving Adapter** for task execution. It is located in the Interface / Infrastructure layer.
* **Initiating Registration**: Registering the timer is a side-effect of the "Create Reservation" use case, which is business logic. The registration is initiated inside `ReservationService` (Application Layer) through the `ReservationExpiryScheduler` interface, decoupling the Application Layer from Redisson infrastructure.
* **Package Isolation**: The scheduler is strictly bounded to the `booking` module/package.

#### 7. Security & Context Bypassing
* **Bypassing Checks**: The internal cancellation method `cancelReservationIfUnpaid(Long reservationId)` runs with system-level authority, bypassing Spring Security context checks, as it is triggered asynchronously by a background system task. Only package-private visibility is exposed to prevent external HTTP route mapping.


## 7. Architectural Retrospective: The "Microservices Tax"
Separating booking (Booking Module in Monolith Core) and payment processing (Payment Microservice) is a classic example of paying the **"Microservices Tax"**:
1. **The Cost of Splitting**: 
   - In a unified monolith on a shared database, this entire process would be a simple, synchronous method call (`paymentService.charge(...)`) inside a local `@Transactional` boundary. A payment failure would immediately roll back or trigger a clean DB update, with zero network lag, zero Kafka events, and no complex stateful pausing logic in the scheduler.
   - By extracting payments into a microservice, we introduced distributed state (Booking DB vs. Payment DB), network boundaries, asynchronous messaging (Kafka), and the need for CDC (Debezium), replicated tables, and complex compensating transactions (Auto-Refunds).
2. **Design Simplifications & Mitigation**:
   - To prevent "event-driven spaghetti code", the architecture deliberately avoids custom event-publishing code. Instead, we use **Direct Database CDC with Fat Events**.
   - The entire lifecycle is driven by updates to a single database entity: the `payments` table in the Payment DB. 
   - A single Kafka consumer in the Booking Module listens to this table's stream. The transitions (`PENDING` ➔ `SUCCESS`/`FAILED`) map cleanly to scheduler state adjustments (`pause` ➔ `cancel`/`reschedule`), keeping code complexity to an absolute minimum.
3. **Justification**:
   - While technically complex, this segregation is justified by the requirement to isolate billing and payment routing from core booking features. By utilizing CDC and an asynchronous task scheduler, we achieve maximum modular isolation with the cleanest possible event model.


## 8. Frontend Integration & UX Design
To provide a premium, seamless user experience on the payment screen and handle the asynchronous backend deletion events, the React Frontend coordinates a client-side visual timer with API validation:

### 8.1 POST-Redirect-GET (PRG) & Timer Initialization
To prevent state loss on page refresh (F5) and eliminate complex state-passing logic, the React Frontend implements the **POST-Redirect-GET (PRG)** pattern for checkout initialization:
1. **Redirect**: After the user selects seats and submits the booking form, the client sends `POST /api/v1/reservations` to the Booking Module. On success, the React router redirects the user's browser to the checkout URL: `/checkout/:reservationId`.
2. **Stateless Load (GET)**: The checkout component `/checkout/:reservationId`, upon mounting, **always** makes a standard `GET /api/v1/reservations/:reservationId` call to the Booking Module (Core Backend).
   - *Why the Core Backend?*: The Booking Module database is the absolute source of truth for reservation details (amount, currency, status, expiresAt). 
   - *No Race Conditions / Lag*: Since the reservation was created synchronously prior to the redirect, the record is guaranteed to exist. Querying the Core Backend directly eliminates any CDC replication lag during load, completely removing the need for loading spinners or client-side polling loops on page mount.
3. **Timer Initialization**: 
   - The React client extracts `expiresAt` from the Booking Module's GET response, calculates `remainingTime = expiresAt - Date.now()`, and starts the ticking countdown helper.
4. **Visual Warning States**:
   - **Green/Neutral (10:00 - 02:00)**: Display timer text normally: *"Please complete your payment within 08:45. Your seats are locked."*
   - **Amber/Urgent (02:00 - 00:00)**: The timer turns red and pulses slightly to create urgency.
   - **Expired (00:00)**: 
     - Instantly disable the credit card input fields and the "Pay" button.
     - Show an overlay modal: *"The seat reservation period has expired. The seats have been released. Please return to the seating chart to book again."*
     - Clear local storage/state related to the reservation.

### 8.2 Lazy Validation on Submission
To account for clock drift or edge cases where the timer expires exactly during checkout submission:
1. If the user submits the payment form but the reservation has already timed out, the Payment Service's internal GET call to the Booking Module returns a reservation with status `TIMED_OUT`. 
2. The Payment Service aborts the charge and returns `400 Bad Request` (or `410 Gone`) to the client.
3. The frontend catches this specific HTTP error code and displays the expiration notification: *"The seat reservation period has expired (Timed Out). Please repeat your booking."*
4. This approach requires **zero extra polling endpoints or real-time infrastructure**, relying entirely on standard HTTP error responses.

### 8.3 Continuous Countdown on Payment Failure
When Stripe returns a synchronous failure response (e.g., `402 Payment Required` due to insufficient funds):
1. **Transition Back**: The React client hides the processing loading spinner and re-enables the credit card fields, allowing the user to correct their card details or try a different payment method.
2. **Continuous Visual Timer**: Since the backend scheduler never pauses or alters the 10-minute checkout window during payment attempts, the frontend does **not** need to stop, resume, or synchronize the visual timer. It simply keeps ticking down continuously using the original `expiresAt` timestamp.
3. **Immediate Expiry Check**: 
   - If the payment attempt fails *after* the 10-minute mark (e.g., Stripe took 5 seconds to decline a card submitted at 09:58, and it's now 10:03), the calculation yields `remainingTime <= 0`.
   - The React client immediately hides the payment form, triggers the expiration overlay modal, and blocks any further attempts.

---


