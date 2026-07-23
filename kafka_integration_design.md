# Kafka Integration & Error Handling Design Specification

This document details the architectural standards and patterns for Kafka event processing, thread management, and error recovery across the Omnibus core modules and peripheral microservices.

---

## 1. Core Architecture Split

To balance system reliability, development simplicity, and high-performance requirements, the system uses two distinct event consumption strategies depending on the service boundaries:

```mermaid
graph TD
    classDef core fill:#e1f5fe,stroke:#0288d1,stroke-width:2px;
    classDef peri fill:#efebe9,stroke:#5d4037,stroke-width:2px;
    
    A[Kafka Events] --> B(Core Monolith: Booking Module)
    A --> C(Peripheral Services: Payments & Notifications)
    
    B -->|Simple, Local DB & Redis writes| D[Single-Record Consumer]:::core
    B -->|In-Memory Cache Invalidation| D
    C -->|Heavy Network / External I/O| E[Batch Consumer + Thread Pool]:::peri
```

---

## 2. Core Backend (Booking Module) Specification

### Consumption Mode: **Single-Record (Non-Batched)**
Event processing within the modular core is kept strictly synchronous and sequential on a per-partition basis.

### Supported Scenarios:
1. **Payment Confirmation (`PaymentUpdated` with status `SUCCESS`):**
   * **Action:** Marks a reservation as `CONFIRMED` in the Postgres database and removes the corresponding timeout task from Redis.
   * **Rationale:** These operations are extremely fast (1-5ms database and memory writes) and occur naturally spaced out as users complete checkouts. Single-record consumption avoids batching overhead, keeps the transactional boundary clean, and guarantees that a failure in one confirmation does not affect other independent users.
2. **Cache Invalidation (`cache-invalidation-topic`):**
   * **Action:** Invalidates keys in the local, in-memory **Caffeine Cache**.
   * **Error Policy:** **Log & Ignore (No DLT/DLQ).**
     Since Caffeine is an ephemeral in-memory cache, if an instance crashes or lags, it will eventually be terminated by Kubernetes liveness/readiness probes. The newly started pod will boot with an empty (cold) cache, naturally loading fresh data from the database. Retrying or archiving cache invalidations in a DLT is redundant and unnecessary.

---

## 3. Peripheral Services (Payments & Notifications) Specification

### Consumption Mode: **Batch Processing with Multithreaded Execution**
These services work directly with external, slow network APIs (Stripe for Payments, Brevo for Notifications) and require batching to prevent network bottlenecks and N+1 query bottlenecks.

### Detailed Lifecycle & Workflow:

```mermaid
sequenceDiagram
    autonumber
    participant K as Kafka Broker
    participant W as Worker (Payments/Notifications)
    participant Core as Booking Module REST
    participant Ext as External API (Stripe/Brevo)
    participant DLT as Kafka DLT

    K->>W: Poll batch of records (e.g. offsets 1000 - 1099)
    opt Bulk REST Query (Notifications only)
        W->>Core: POST /api/internal/.../bulk (Collect details for all IDs)
        Core-->>W: Return list of Reservation details
    end
    
    Note over W: Parallel Execution via Thread Pool / CompletableFuture
    par For each item in batch
        W->>Ext: Send Request (Stripe refund / Brevo Email)
        Ext-->>W: Return Response (Success / 4xx / 5xx / Timeout)
    end
    
    Note over W: Thread-safe Collection gathers results: Success vs Failure
    
    alt Has Retriable Failures (e.g., 5xx or connection/read timeouts)
        W->>DLT: Publish failed records manually to DLT/Retry Topic
    end
    
    W->>K: Acknowledge & Commit Offset 1100 (Entire Batch)
    Note over W: Offset moves forward. Main topic has 0 duplicates!
```

### Key Processing Rules:

1. **Batch Fetching & Bulk Querying (Pull optimization):**
   * The listener pulls a batch of events (e.g., up to 20).
   * For the **Notification Service**, it gathers all target `reservation_id`s and executes **one single bulk REST request** to the Booking Module to fetch all needed passenger/route details in one database query, completely resolving the N+1 network request problem.
2. **Parallel Execution (I/O optimization):**
   * Once details are retrieved, the worker processes the events in parallel using a managed thread pool (using `CompletableFuture` or `parallelStream`).
   * Concurrent REST calls are made to Stripe (for refunds) or Brevo (for emails). Since they run in parallel (e.g., 20 emails split across 4 threads), processing is extremely fast, eliminating the risk of exceeding Kafka's `max.poll.interval.ms`.
3. **Thread-Safe State Management:**
   * Results from the concurrent threads (Success, Permanent Failure, Retriable Failure) are collected into a thread-safe data structure (e.g., `ConcurrentLinkedQueue` or `ConcurrentHashMap`) for final evaluation.
4. **Idempotency Enforcement:**
   * **Stripe Gateway Level:** Ensured by passing an `Idempotency-Key` (UUID of the reservation) for payment intents, and by specifying the target `transaction_id` for cancels and refunds.
   * **Database Level (Payments Schema):** Enforced via a **PostgreSQL Partial Unique Index** on `reservation_id` where status is active (`PENDING` or `SUCCESS`):
     ```sql
     CREATE UNIQUE INDEX idx_payments_active_reservation 
     ON payments(reservation_id) 
     WHERE status IN ('PENDING', 'SUCCESS');
     ```
     This prevents concurrent API calls from creating duplicate active payments for the same reservation at the database level, throwing a `UniqueViolation` which is caught and returned as `409 Conflict`.
   * **SMTP / Email Notifications:** Since email delivery APIs do not natively support transactional idempotency, the system **accepts a negligible risk of duplicate emails** during rare network timeout scenarios (where the server processed the email but timed out before returning the response). This avoids the substantial performance overhead of implementing a Redis-based delivery tracking cache.
5. **Non-Blocking Error Recovery & DLT/Retry Routing:**
   * **Successful Tasks & Permanent Failures (e.g., 4xx or invalid data):** Marked as processed. (Permanent failures are logged as `CRITICAL` or skipped since retrying will not resolve them).
   * **Transient Failures (e.g., 5xx, socket timeouts):** These failed tasks are **manually published directly to the DLT** (or a delayed Retry Topic) from our application code.
   * **Commit of the Entire Batch:** Once failures are safely routed, the worker commits the entire batch offset in the main topic.
6. **Sequential Retry Consumer Execution:**
   * While the main topic uses batching and parallelism for throughput, **Retry Consumers** (listening to `[topic]-retry-X`) process messages **sequentially (one-by-one / single-record)**.
   * This allows the retry listener thread to block/sleep for the configured delay period (e.g., 1 minute) to enforce backoff rules on a per-message basis, which is highly efficient since the volume of failed messages is extremely small.

---

## 4. Key Configuration Parameters

To ensure stability during parallel batch processing, the following properties are standardized:
* `spring.kafka.consumer.max-poll-records`: **20** (Small, safe batch size to keep memory footprint low and guarantee fast processing).
* `spring.kafka.consumer.properties.max.poll.interval.ms`: **60000 to 90000** (1 to 1.5 minutes - provides a safe buffer for 20 records processed concurrently by 4 threads; even if all 20 calls time out at 5 seconds, the total execution time is capped at 25 seconds).
* `spring.kafka.listener.ack-mode`: `MANUAL_IMMEDIATE` or `BATCH` (Managed carefully alongside manual DLT forwarding).
* **External Request Timeouts (Stripe/Brevo):** Connection and read timeouts are set to **5 seconds (Fail-Fast)**. This prevents slow API responses from blocking thread pools and ensures that transient errors are quickly failed and retried.

