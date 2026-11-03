# Operations Guide

This document is the source of truth for local runtime configuration and the GitLab/k3s
deployment. The deployable system combines a modular Spring Boot Core, a separate Payment Service,
a Spring Cloud API Gateway, and a separately built React client. PostgreSQL 15, one teaching Redis
instance, one teaching Kafka broker, Debezium Connect, and per-pod Caffeine caches support those
application components.

## Required runtime configuration

The backend has no packaged database password or JWT signing key. Set:

- `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`;
- `JWT_PRIVATE_KEY` and `JWT_PUBLIC_KEY` as Spring resource locations such as
  `file:/absolute/path/jwt-private.pem`;
- `INTERNAL_SYSTEM_TOKEN`, shared only by Core and Payment Service and at least 32 random
  characters long;
- optional `JWT_EXPIRATION`, in milliseconds; the default is 12 hours;
- optional `TRIP_SEARCH_CACHE_TTL` and `TRIP_SEARCH_CACHE_MAXIMUM_SIZE`; defaults are `30s`
  and `512` entries;
- `KAFKA_BOOTSTRAP_SERVERS`, `CDC_TOPIC`, `CDC_HEARTBEAT_TOPIC`, and a unique CDC instance ID
  when cache CDC is enabled;
- `RESERVATION_TIMEOUT_ENABLED` and `RESERVATION_TIMEOUT_REDIS_ADDRESS` when distributed
  reservation deadlines are enabled; optional lease, retry, and recovery intervals default to
  30 seconds, while PostgreSQL reconciliation defaults to 60 seconds;
- `PAYMENT_CDC_ENABLED`, `PAYMENT_CDC_TOPIC`, and one stable
  `PAYMENT_CDC_CONSUMER_GROUP_ID` shared by all backend replicas when payment CDC is enabled;
- `RESERVATIONS_CDC_TOPIC`, shared by Core cache invalidation and the Payment Service reservation
  lifecycle consumer;
- Payment Service uses `KAFKA_BOOTSTRAP_SERVERS`, `PAYMENT_REFUND_COMMANDS_ENABLED`,
  `PAYMENT_REFUND_COMMANDS_TOPIC`, and one stable `PAYMENT_REFUND_COMMANDS_CONSUMER_GROUP_ID`
  shared by all of its replicas when refund-command consumption is enabled;
- Payment Service uses `PAYMENT_RESERVATIONS_ENABLED`, `PAYMENT_RESERVATIONS_TOPIC`,
  `PAYMENT_RESERVATIONS_RETRY_TOPIC`, and one stable `PAYMENT_RESERVATIONS_CONSUMER_GROUP_ID`
  shared by all replicas when reservation-closure reconciliation is enabled;
- Payment Service optionally uses `STRIPE_WEBHOOK_SECRET`, the `whsec_...` signing secret of the
  registered webhook endpoint, and `STRIPE_WEBHOOK_TOLERANCE` (default `5m`); see
  [Stripe webhooks](#stripe-webhooks);
- API Gateway uses `BACKEND_URI` for the broad `/api/**` route and `PAYMENT_SERVICE_URI` for the
  higher-priority `/api/payments/**` route;
- optional `PORT`; local Maven defaults to `8081`, while the container defaults to `8080`.

Never use the test fixture keypair from `src/test/resources` outside automated tests. It is
publicly known and is not packaged in the runtime JAR.

## Local key generation

Generate an environment-specific RSA keypair outside tracked source directories:

```bash
mkdir -p .local/keys
openssl genpkey -algorithm RSA \
  -pkeyopt rsa_keygen_bits:3072 \
  -out .local/keys/jwt-private.pem
openssl pkey \
  -in .local/keys/jwt-private.pem \
  -pubout \
  -out .local/keys/jwt-public.pem
chmod 0600 .local/keys/jwt-private.pem
```

`.local/`, `.env`, and `.env.*` are ignored by Git.

## Docker Compose

Create an ignored `.env` file:

```dotenv
POSTGRES_DB=appdb
POSTGRES_USER=app
POSTGRES_PASSWORD=replace-with-a-random-local-password
JWT_PRIVATE_KEY_FILE=./.local/keys/jwt-private.pem
JWT_PUBLIC_KEY_FILE=./.local/keys/jwt-public.pem
INTERNAL_SYSTEM_TOKEN=replace-with-at-least-32-random-characters
```

Generate the database password with `openssl rand -base64 32`. Then validate and start:

```bash
docker compose config
docker compose up --build
```

The API Gateway is available at `http://localhost:8080`, Core is bound to loopback on `8081`, and
the Payment Service has a loopback-only diagnostic binding on `8082`. Browser calls to
`/api/payments/**` go through the Gateway; the remaining `/api/**` calls go to Core. PostgreSQL and
the Kafka Connect REST API bind only to loopback (`5432` and `8083`). Redis and Kafka are internal
to the Compose network.
Redis uses append-only persistence with `appendfsync everysec` and refuses writes instead of
evicting deadline entries. Compose creates the Kafka topics, starts Core and Payment Service so
both Flyway schemas exist, and then idempotently registers the Debezium connector. A one-shot
PostgreSQL container then republishes refund commands created by migration backfill and
`TIMED_OUT` or `CANCELLED` reservations changed before the updated `no_data` connector was
running.
A final synthetic bootstrap event clears Trip Search entries loaded before replication-slot
creation. The k3s pipeline performs the same refund-command republish and closes the Trip Search
bootstrap window by replacing every backend pod after connector registration. This republish makes
the rollout order safe even when an overdue reservation times out before the connector route is
updated. Account-state
bootstrap uses a genuine Debezium heartbeat in both environments. A short-lived init service copies
both key files into a private backend volume and copies only `public.pem` into the Payment Service
volume. Both volumes are owned by the non-root application UID and mounted read-only.

The Compose and k3s CDC setup deliberately reuses the application database account. The official
Debezium container is intended for evaluation, Kafka has one plaintext broker with replication
factor one, and Redis is a single persistent instance without Sentinel or Cluster. None of these
components is highly available. These are explicit teaching shortcuts, not a production security
or durability model.

To load the large synthetic demonstration dataset, explicitly add this to `.env`:

```dotenv
SPRING_PROFILES_ACTIVE=demo
```

The default profile never executes `data.sql` and never runs `DatabaseSeeder`.

## Trip Search cache and CDC flow

`GET /api/trips/search` normalizes the effective terminal/city/date/passenger criteria and checks
the current backend pod's Caffeine cache before entering the transactional PostgreSQL service.
The cache is bounded to 512 keys and expires entries after 30 seconds. Empty results are cached as
well. Caffeine performs one loader invocation for simultaneous requests with the same key in one
pod; different pods intentionally load independently.

PostgreSQL runs with logical WAL. Debezium uses `pgoutput`, watches `trip`, `route`, `route_stop`,
`terminal`, `bus`, `user`, `reservation`, and `reservation_passenger`. Search-table changes route
to `omnibus.cache-invalidation`; reservation changes route to `omnibus.reservations`. The Core
cache consumer subscribes to both topics, so a reservation lifecycle change still invalidates Trip
Search while Payment Service can receive the reservation status. Only primary keys plus
`user.is_banned` and reservation `status`/`updated_at` are emitted, so email, password hash,
booking reference, and passenger data do not enter Kafka. One event batch produces one coarse
`invalidateAll()`. This is intentionally simpler than maintaining a reverse index from database
rows to cache keys.

Kafka delivers each record once per consumer group. Therefore backend replicas must never share
the same CDC group. The k3s Deployment injects the pod UID as `CDC_INSTANCE_ID`; Spring combines
it with a startup UUID, so pod A, pod B, and pod C each receive the same change and a restarted JVM
also rebuilds its fresh in-memory state by replaying retained events. Compose uses the same rule
with a fixed instance label. The invalidation topic retains 24 hours of events and is not compacted.

There is a load/invalidation race guard: an invalidation advances a local generation before
clearing Caffeine. If a PostgreSQL loader that started earlier completes afterwards, its old
generation is rejected and loaded once more instead of repopulating stale data. Kafka or Debezium
outage does not remove the backend from service; the 30-second TTL bounds stale search display,
while reservation creation still performs authoritative PostgreSQL checks and advisory locking.

Useful local diagnostics:

```bash
docker compose ps
docker compose logs kafka debezium-connect debezium-init app payment-service
docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server kafka:9092 \
  --topic omnibus.cache-invalidation \
  --from-beginning
curl --fail --silent http://127.0.0.1:8083/connectors/omnibus-postgres-cdc/status
```

If Debezium is offline long enough to exceed PostgreSQL's 512 MB replication-slot WAL cap, the
slot can become invalid. Stop Connect, delete and recreate only `omnibus_cache_slot`, then rerun
the idempotent connector registration. Do not drop the slot during an ordinary application
rollback.

## Reservation closure and payment reconciliation

The reservation payment window is ten minutes. During reservation creation, Core commits the new
`PENDING` row to PostgreSQL and an `AFTER_COMMIT` listener then adds its absolute deadline to a
Redis sorted set. This matches the booking sequence contract and prevents a Redis task from
becoming visible for an uncommitted reservation. If Redis cannot accept the task, the reservation
remains the source-of-truth row and periodic reconciliation registers the missing deadline after
Redis recovers.

Each Core pod subscribes to a small Redis Pub/Sub wake-up channel and keeps a local timer for the
earliest score. At the deadline, a Lua script atomically moves one member from the scheduled set to
a processing set with a 30-second lease. All pods may wake, but only one receives that member. The
worker then locks the reservation row in PostgreSQL and changes only `PENDING` to `TIMED_OUT`.
Already confirmed, cancelled, expired, or missing reservations are acknowledged without another
state transition. A processing failure requeues the deadline; a worker crash leaves the member in
the processing set until another pod recovers the expired lease.

On Core startup and every 60 seconds, every current `PENDING` reservation is reconciled from its
database `created_at`. The registration Lua script inserts a member only when it is absent from
both scheduled and processing sets, so repeated scans from several pods are idempotent. This makes
PostgreSQL the source of truth and Redis a rebuildable execution index: an empty Redis volume, a
scheduler-disabled deployment, an AOF loss, or a missed after-commit write is repaired without
inventing a second deadline. Deadlines already in the past are scheduled immediately. The
readiness component `reservationTimeout` reports Redis failures and keeps a failed worker task
visible until that same task succeeds; liveness remains independent so Kubernetes drains a broken
pod without forcing a restart loop.

Debezium publishes reservation row changes to `omnibus.reservations`. All Payment Service replicas
share `omnibus-payment-reservation-lifecycle-v1`, so exactly one active replica handles a record at
a time. Only `TIMED_OUT` and `CANCELLED` events cause payment work; other current or future Core
statuses are ignored without poisoning the partition:

- no active `PENDING` or `COMPLETED` payment row exists: durably copy the event to
  `omnibus.reservation-timeout-retry` and
  acknowledge the main topic; the retry lane waits only for the remainder of 30 seconds from the
  reservation transition, then checks again and acknowledges if no active payment appeared; this
  also covers an existing `FAILED`, `CANCELLED`, or `REFUNDED` payment history;
- the payment is `PENDING` without an attached provider session: use the same delayed retry lane
  and never claim local cancellation, because `openSession` may already be running outside the
  database transaction;
- the provider still requires action: cancel the provider session authoritatively, then mark it
  `CANCELLED` with a reason matching the reservation closure;
- the provider reports that the session is already cancelled: converge the local payment to
  `CANCELLED`; this recovers a crash between remote cancellation and the local database commit;
- the provider reports a decline or that the session does not exist: mark it `FAILED`; malformed
  or ambiguous responses stay unacknowledged and retry;
- the provider reports success: persist `COMPLETED`; the existing payment CDC consumer in Core
  records `REFUND_REQUIRED` and the existing outbox commands the refund;
- the payment is already `COMPLETED`: do not refund directly from the closure consumer; wait for
  the same Core settlement and refund-outbox lane.

This separation gives the provider-success fact one owner and the refund command one durable
owner. The closure consumer never performs a direct refund, which avoids racing the existing
payment-completion consumer and issuing two refunds. Kafka delivery is at least once; database
state checks, the provider payment ID, and the existing refund-command idempotency make replays
safe. Publishing the delayed copy completes before the main offset is acknowledged; a crash can
produce a duplicate retry record, which is harmless. The separate retry partition may wait up to
30 seconds without blocking later records in `omnibus.reservations`; historical rollout events use
their old `updated_at` and are checked immediately. If no provider ID is attached after the grace
period, the local payment remains `PENDING` instead of making a false cancellation claim. The retry
record stays unacknowledged, so a later database repair can converge it and the unresolved
financial state remains operationally visible. Other processing failures are also retried
indefinitely. The Payment Service readiness component `reservationClosures` fails until a later
successful retry of the same topic/partition/offset; traffic in the other closure lane cannot hide
that failure.

The physical retry topic keeps its historical name `omnibus.reservation-timeout-retry`. Renaming
it would require a separate topic-and-offset migration without changing business behavior; the
logical consumer, health component, and logs use the narrower `reservation closure` terminology.

Payment initiation also closes the cross-service race around the ten-minute boundary. After a
provider session is attached, Payment Service asks Core for current eligibility again. A definite
closure cancels the provider session first and only then changes local `PENDING` to `CANCELLED`.
While `openSession` is in flight, closure handling deliberately leaves the no-session row
`PENDING`; the delayed retry and the post-attachment Core check reconcile it once the provider ID
is visible. Provider cancellation is an authoritative port contract: ambiguous or
already-successful cancellation must fail and be reconciled, never be reported locally as
cancelled. The Stripe adapter cancels the PaymentIntent and treats an already-cancelled intent as
success; Stripe refuses to cancel a succeeded intent, and that refusal surfaces as a failure. A
process crash between remote session creation and recording its ID is repaired by the
`payment_intent.created` webhook, which attaches the ID so this retry can cancel the intent (see
[Stripe webhooks](#stripe-webhooks)). Without `STRIPE_WEBHOOK_SECRET` that crash still needs an
operator to attach or cancel the intent by hand.

Core enforces the hard deadline again when consuming `Payment.COMPLETED`. Under the reservation
row lock it compares the payment's `paid_at` with `created_at + 10 minutes`. A late success changes
the still-pending reservation to `TIMED_OUT` and writes the existing `REFUND_REQUIRED` receipt and
refund command instead of confirming the booking. Redis timing therefore improves prompt seat
release but is not the sole enforcement point for the business cutoff.

Redis is deliberately a simple single-node teaching deployment with AOF persistence. It
demonstrates coordination across horizontally scaled Core pods, but PostgreSQL backfill—not Redis
replication—is the recovery strategy. Production would also require authenticated/TLS Redis,
monitoring of queue age and processing leases, and a highly available Redis topology.

Useful timeout diagnostics:

```bash
docker compose exec redis redis-cli ZRANGE omnibus:reservation-timeouts:scheduled 0 -1 WITHSCORES
docker compose exec redis redis-cli ZRANGE omnibus:reservation-timeouts:processing 0 -1 WITHSCORES
docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server kafka:9092 \
  --topic omnibus.reservations \
  --from-beginning
docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server kafka:9092 \
  --topic omnibus.reservation-timeout-retry \
  --from-beginning
curl --fail --silent http://localhost:8081/actuator/health/reservationTimeout | jq
curl --fail --silent http://localhost:8082/actuator/health/reservationClosures | jq
```

`reservationTimeout` is a Core health component, so the diagnostic deliberately uses Core's
loopback port `8081`; the Gateway on `8080` does not proxy application Actuator endpoints.

## Payment completion CDC flow

Payment Service commits the provider result and its own `COMPLETED` state in one database
transaction. The existing Debezium connector reads `payment_service.payments` from PostgreSQL WAL
and routes that table to `omnibus.payments`. Its column allowlist contains only the payment ID,
reservation and user IDs, exact amount and currency, status, provider transaction ID, and payment
time. Payment tokens and payment method identifiers do not enter Kafka. PostgreSQL `NUMERIC` is
encoded as a JSON string so Core can compare money as `BigDecimal` without a binary Decimal or
floating-point conversion.

Payment initiation still validates Core before opening a provider session. During confirmation, an
existing provider session is reconciled first because its terminal result is an external financial
fact. `SUCCEEDED` is persisted as `COMPLETED` even if Core is unavailable or the reservation has
already closed; the CDC consumer then decides whether to confirm or compensate. `DECLINED` is
persisted as `FAILED`. Only a non-terminal `REQUIRES_ACTION` result performs another Core eligibility
check. A Core rejection or outage leaves that payment `PENDING`: local `CANCELLED` would be unsafe
until a provider adapter can prove that the remote session was cancelled and can no longer succeed.
With Stripe, a PaymentIntent the customer never confirmed stays `REQUIRES_ACTION`, so these
payments stay `PENDING` until the reservation-closure flow cancels the intent remotely.

All backend replicas share the stable `omnibus-booking-payment-confirmation-v1` group. With the
teaching topic's single partition, one pod processes a record and the others are failover consumers.
This is deliberately different from the unique per-pod groups on `omnibus.cache-invalidation`,
where every replica must clear its own Caffeine state. `omnibus.payments` retains at most seven
days or 256 MiB. An outage or rollback that exceeds either bound requires a payment backfill before
traffic resumes.

For a completed payment, Core locks the reservation row and validates owner, amount, currency, and
the current account state. A banned owner is never confirmed; the financial fact is retained as a
`REFUND_REQUIRED` receipt and enters the refund lane. A `PENDING` reservation is changed to
`CONFIRMED` only while its trip is `SCHEDULED` or `IN_PROGRESS`. In the same Core database
transaction, the consumer inserts an immutable
`payment_completion_receipt` keyed by the Payment Service `payment_id`. It stores the safe payment
facts and the terminal `CONFIRMED` or `REFUND_REQUIRED` outcome. There is deliberately no foreign
key to a reservation or user: a completed payment for a missing or deleted reservation must still
leave durable financial evidence.

Only the same `payment_id` with the same reservation, user, amount, currency, provider transaction,
and payment timestamp is a replay. It returns the stored outcome without applying reservation rules
again. Reusing a payment ID with different facts is treated as a contract-integrity failure and is
not acknowledged. A `CONFIRMED` or `COMPLETED` reservation without that payment's receipt is not
assumed to be a replay: the new payment is recorded as `REFUND_REQUIRED`. This distinguishes Kafka
redelivery from a separate second charge. Database constraints also prevent two confirmed receipts
for one reservation and one provider transaction appearing under two payment IDs.

An expired, timed-out, cancelled, missing, or mismatched reservation is never resurrected, but its
valid completed-payment event still receives a durable refund-required receipt. A payment arriving
after trip cancellation also cancels a still-pending reservation with
`TRIP_CANCELLED_DURING_PAYMENT`. If the Core transaction fails, both the reservation change and
receipt roll back before the Kafka offset can advance.

Kafka delivery is at least once, not exactly once. The record listener commits its offset only
after the Core transaction returns. A malformed contract record is retried indefinitely and blocks
the one payment partition instead of being silently skipped. The `paymentCdc` health contributor
then makes backend readiness fail while liveness remains healthy, so Kubernetes drains traffic
without creating a restart loop. A later successful retry restores readiness. A valid payment that
cannot be applied is acknowledged after emitting a structured `payment_refund_required` warning.
Business outcome logs are written only after the Core transaction commits.

The refund warning is not the only durable evidence. Every new `REFUND_REQUIRED` receipt and its
refund command are written in the same Core transaction. Replaying an older `REFUND_REQUIRED`
receipt repairs a missing command. User cancellation also writes a command when the reservation has
a confirmed Payment Service receipt. New browser builds use the Payment Service exclusively, and
the legacy Core endpoint is disabled. Deploy this removal only after the Gateway route and frontend
cutover are verified; cached older browser assets receive `404` from the removed path.

This educational deployment intentionally accepts two operational gaps. Bulk trip cancellation is
not yet serialized with payment settlement, and a poison refund command drains readiness but still
requires manual database/Kafka inspection because no quarantine or replay UI exists. These do not
change the success, decline, timeout/retry, individual cancellation, or late-payment demonstrations;
they must be closed before treating the system as a real payment platform.

The connector keeps `snapshot.mode=no_data`. On the first public cutover, deploy the receipt-aware
Core consumer and connector configuration before deploying the Gateway route. The repository's k3s
job follows that order. If a database already contains legitimate `COMPLETED` rows from earlier
direct Payment Service calls, reconcile or backfill them before enabling the route. Rows already
consumed by the pre-receipt consumer have advanced the shared
group offset and may have confirmed reservations without receipts. Replaying such a payment through
the new consumer intentionally records `reservation_already_settled_without_receipt`; an operator
must verify the original charge before deciding whether to adopt it or refund it.

Do not roll Core back to a version that predates settlement receipts while the payment route is
enabled. That consumer can confirm a reservation without recording its payment ID. Disable new
payment traffic first, then audit or backfill completed Payment Service rows before restoring the
route.

The same restriction applies to an incompatible future change to the receipt contract: old and new
backend pods briefly share the payment consumer group. Such a change requires a backward-compatible
consumer or a staged maintenance rollout that temporarily disables payment initiation. Ordinary
compatible releases can keep the Gateway route enabled.

## Stripe webhooks

`/api/payments/confirm` records a payment only if the browser comes back after confirming the
PaymentIntent. Stripe webhooks record it when the browser does not: the tab was closed after
3-D Secure, or Payment Service stopped between creating the intent and storing its ID. They are
optional. Without `STRIPE_WEBHOOK_SECRET` the endpoint answers `503 WEBHOOK_NOT_CONFIGURED`, and
with `PAYMENT_GATEWAY_PROVIDER=stripe` the service logs a warning at startup.

### Endpoint and verification

`POST /api/payments/webhooks/stripe` reaches Payment Service through the Gateway's existing
`/api/payments/**` route. Both the Gateway and Payment Service let exactly this path, and only
`POST`, through without a JWT; every other payment path, and `GET` on this one, still needs a
passenger token. Payment Service's chain for the path has no resource server, so a stray
`Authorization` header does not fail a delivery.

The request is authenticated by `Stripe-Signature` instead. Payment Service computes HMAC-SHA256
of `<t>.<raw body>` with the signing secret and compares it in constant time with every `v1`
signature in the header. There is one per active secret while a rolled secret is still valid. The
`v0` signature of test events is ignored. A signed timestamp more than `STRIPE_WEBHOOK_TOLERANCE`
(default `5m`) from the pod's clock is refused, which stops a captured request from being replayed
later. Stripe signs every retry afresh, so its own retries are not affected; keep the node clocks
NTP-synchronised. A failed check answers `400 WEBHOOK_SIGNATURE_INVALID` and changes nothing. The
log line names the reason (`MISSING_HEADER`, `MALFORMED_HEADER`, `NO_MATCHING_SIGNATURE`,
`TIMESTAMP_OUTSIDE_TOLERANCE`) and never the payload. Stripe also publishes its sender IP ranges;
this deployment does not allowlist them and relies on the signature alone.

### Events

| Event | Effect on a `PENDING` payment |
|---|---|
| `payment_intent.succeeded` | `COMPLETED`; Core then confirms or compensates through the payment CDC flow |
| `payment_intent.payment_failed` | `FAILED` |
| `payment_intent.canceled` | `CANCELLED` |
| `payment_intent.created` | no status change; attaches the intent ID to a payment that lost it |

These are the transitions `/confirm` applies, through the same code. A payment that is no longer
`PENDING` keeps its status, so whichever of `/confirm` and the webhook arrives first decides, and a
late or out-of-order event changes nothing. Other event types are answered `200 IGNORED`.

The payment is found by `external_transaction_id`. If no payment has that ID, Payment Service uses
the `payment_token` it put in the intent's metadata. A payment found that way adopts the intent ID
only while it is `PENDING`, has no ID yet, and matches the intent's amount and currency. That case
is the crash between `openSession` and storing the ID: the browser never received a client secret,
so the intent is never confirmed and `payment_intent.created` is the only event Stripe sends for
it. Once the ID is attached, the reservation-closure retry that was waiting for it (see
[Reservation closure and payment reconciliation](#reservation-closure-and-payment-reconciliation))
cancels the intent with Stripe and the payment locally.

### Idempotency and responses

Each event ID is inserted into `payment_service.processed_stripe_events` in the same transaction as
the payment change. A redelivery of a processed event answers `200 DUPLICATE` and changes nothing.
A failure rolls both back and answers `500`, so Stripe delivers the event again: three times over a
few hours in a sandbox, for up to three days in live mode. The table is not pruned automatically;
rows older than Stripe's retry window can be deleted. It is not in the Debezium table list, so it
never reaches Kafka.

| Response | Meaning |
|---|---|
| `200` `{"outcome": "PROCESSED"}` | applied; a payment that was already terminal kept its status |
| `200` `{"outcome": "DUPLICATE"}` | this event ID was processed before |
| `200` `{"outcome": "UNMATCHED"}` | no payment matches the intent |
| `200` `{"outcome": "IGNORED"}` | the event type is not handled |
| `400` | signature missing, invalid, or stale; or a signed body that is not a usable event |
| `503 WEBHOOK_NOT_CONFIGURED` | no `STRIPE_WEBHOOK_SECRET` |

The Dashboard shows each response under the endpoint's **Event deliveries**.

Two cases are logged at `ERROR`, because retrying cannot fix them and they need a person:
`payment_intent.succeeded` for an intent that carries an Omnibus `payment_token` but matches no
payment, and for a payment that had already ended as `FAILED` or `CANCELLED`. Either way money was
taken without a completed payment; reconcile it by hand, for example by refunding it in the Stripe
Dashboard. An intent without an Omnibus `payment_token`, such as one from `stripe trigger` or from
another integration on the same account, is logged at `INFO` only.

### Registering the endpoint (test mode)

1. In the Stripe Dashboard, switch to test mode, open **Workbench → Webhooks**, and choose
   **Create an event destination**.
2. Choose **Your account** and the **Snapshot** payload; thin events are not supported. Choose the
   API version `2025-03-31.basil`, which matches the default `STRIPE_API_VERSION`.
3. Select the four events in the table above.
4. Choose **Webhook endpoint** and enter `https://<INGRESS_HOST>/api/payments/webhooks/stripe`.
   Traefik already publishes `/api` through the Gateway, so the ingress needs no change.
5. Reveal the signing secret (`whsec_...`).

On k3s, add the secret to the existing `omnibus-stripe-secret` and restart the pods, which read it
at startup. `kubectl create` cannot add a key to an existing Secret, so render and apply it with
all three keys:

```bash
kubectl create secret generic omnibus-stripe-secret -n omnibus \
  --from-literal=secret-key=sk_test_... \
  --from-literal=publishable-key=pk_test_... \
  --from-literal=webhook-secret=whsec_... \
  --dry-run=client -o yaml | kubectl apply -f -
kubectl rollout restart deployment/payment-service -n omnibus
```

The `webhook-secret` key is optional in the Deployment, so a pod without it still starts.

With Docker Compose, set `STRIPE_WEBHOOK_SECRET` in `.env` and run
`docker compose up -d payment-service`. A local stack has no public HTTPS URL, so forward events
with the Stripe CLI instead of registering an endpoint:

```bash
stripe listen --forward-to localhost:8080/api/payments/webhooks/stripe
```

It prints a `whsec_...` secret that is valid while it runs. `stripe trigger payment_intent.succeeded`
then sends a correctly signed event, which is answered `200 UNMATCHED` because no Omnibus payment
owns it. A test payment through the booking page produces real events; their outcomes appear in
the CLI output and in the Payment Service log.

## Refund command CDC flow

`payment_refund_command` is an append-only Core outbox keyed by the Payment Service `payment_id`.
Each row carries the reservation and user IDs, exact amount and currency, provider transaction ID,
payment time, reason, and command time. Debezium publishes those full, non-secret facts to
`omnibus.payment-refund-commands`. The dedicated `refundTopic` router must remain before the broad
`cacheTopic` router: the table is in the `public` schema and would otherwise be mistaken for a
cache-invalidation source. Payment tokens and payment-method identifiers are not part of the table
or Kafka contract.

The teaching topic has one partition, replication factor one, 64 MiB segments, and
`cleanup.policy=compact`. Its Debezium record key contains `payment_id`, so compaction retains the
latest command for each payment instead of expiring the compensation backlog on a short time or
size window. The outbox is append-only and the connector has `tombstones.on.delete=false`; the
application must not delete command rows or use Kafka tombstones as acknowledgements. This is a
recoverable teaching log, not a highly available financial ledger.

All Payment Service replicas share `omnibus-payment-refund-execution-v1`. Kafka therefore assigns
each command to one active replica rather than broadcasting it to every pod. Delivery is at least
once: the consumer acknowledges only after its database transaction succeeds, and the payment ID
is the end-to-end idempotency key. A replay of an already completed refund is a no-op; changing the
facts for an existing payment ID is a contract error and must not be acknowledged. Refund-command
readiness is exposed as `paymentRefundCommands`; a poison record drains the Payment Service from
readiness while liveness remains healthy so the record can be retried without a restart loop.
This indicator records listener-processing failures only; it does not prove Kafka assignment,
broker reachability, or Debezium freshness before a record reaches the listener.

`snapshot.mode=no_data` is intentionally retained for the shared connector. On an upgrade, Flyway
can backfill command rows before the connector publication includes the new table. After the
connector task reports `RUNNING`, Compose and the k3s deploy job execute this idempotent statement:

```sql
UPDATE payment_refund_command SET requested_at = requested_at;
```

PostgreSQL records those updates in WAL, so Debezium emits every existing command without requiring
a connector snapshot. It is safe to repeat the statement: the stable consumer group and Payment
Service idempotency prevent a second provider refund. Run the same statement manually after
restoring commands from backup or after any deployment that may have created rows while the table
was absent from the connector publication.

On a clean installation, a settlement decision that cannot confirm its reservation writes a
`REFUND_REQUIRED` receipt and command atomically. Cancelling a reservation after its Payment Service
payment was confirmed writes a command in the cancellation transaction. If cancellation or
expiration wins the reservation-row race first, the later completed-payment event sees the terminal
state and creates the same durable compensation. A temporary `COMPLETED` state followed by
`REFUNDED` is therefore the expected audit trail for a provider success that arrived too late.
Replays verify immutable payment facts and repair a missing command without creating a second one;
the first reason remains audit context.

On an upgrade, migration-backfilled rows can also be replayed and handled. Rolling Payment Service
back to a version without the consumer leaves the compacted commands in Kafka; restoring the new
version with the same group resumes from its committed offset. Rolling the connector back stops
publication but does not remove Core rows; after restoring the connector, rerun the update above.
The first Gateway cutover must happen only after the receipt-aware Core and refund consumer are
healthy. Bulk trip cancellation and poison-command tooling remain documented teaching limitations,
not alternate payment paths.

Useful refund diagnostics:

```bash
docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server kafka:9092 \
  --topic omnibus.payment-refund-commands \
  --from-beginning
docker compose exec postgres sh -c \
  'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "SELECT payment_id, reservation_id, reason, requested_at FROM payment_refund_command ORDER BY requested_at DESC LIMIT 20"'
curl --fail --silent http://localhost:8082/actuator/health/paymentRefundCommands | jq
```

Useful payment diagnostics:

```bash
docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server kafka:9092 \
  --topic omnibus.payments \
  --from-beginning
docker compose logs --no-log-prefix app | jq -c \
  'select(.event.action == "payment_reservation_confirmed" or .event.action == "payment_refund_required")'
docker compose exec postgres sh -c \
  'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "SELECT payment_id, reservation_id, outcome, reason, processed_at FROM payment_completion_receipt ORDER BY processed_at DESC LIMIT 20"'
curl --fail --silent http://localhost:8081/actuator/health/paymentCdc | jq
```

`paymentCdc` is likewise a Core health component and therefore uses the direct `8081` diagnostic
binding rather than the Gateway.

## Local Maven and frontend

With PostgreSQL already available:

```bash
export SPRING_DATASOURCE_URL='jdbc:postgresql://localhost:5432/appdb'
export SPRING_DATASOURCE_USERNAME='app'
export SPRING_DATASOURCE_PASSWORD='replace-with-the-same-password'
export JWT_PRIVATE_KEY="file:$PWD/.local/keys/jwt-private.pem"
export JWT_PUBLIC_KEY="file:$PWD/.local/keys/jwt-public.pem"
./mvnw spring-boot:run
```

Run the API Gateway in another terminal:

```bash
export JWT_PUBLIC_KEY="file:$PWD/.local/keys/jwt-public.pem"
export BACKEND_URI='http://localhost:8081'
./mvnw -f gateway/pom.xml spring-boot:run
```

The Gateway applies a fixed-window limit to every `/api/**` request except `OPTIONS` requests:
5,000 requests per client socket IP over five minutes by default. Configure it with
`GATEWAY_RATE_LIMIT_ENABLED`, `GATEWAY_RATE_LIMIT_REQUESTS_PER_WINDOW`,
`GATEWAY_RATE_LIMIT_WINDOW`, `GATEWAY_RATE_LIMIT_MAX_CLIENTS`, and
`GATEWAY_RATE_LIMIT_TRUSTED_PROXY_HOPS`. Allowed responses expose the limit, remaining quota, and
reset time. Requests above the quota return `429 Too Many Requests` with the same headers,
`Retry-After`, and the request trace ID.

This is deliberately a single-instance teaching implementation. Its state is reset when the
Gateway restarts, and each Gateway replica owns a separate quota. Keep one Gateway replica until
the state is moved to Redis. Local runs default to zero trusted proxy hops and therefore use the
direct socket address. The k3s Deployment sets one trusted hop for Traefik and uses the last
trusted `X-Forwarded-For` value. Do not increase this value unless another trusted proxy is added
in front of the Gateway.

The current teaching cluster treats workloads inside the cluster as trusted. A ClusterIP is not a
security boundary: until a NetworkPolicy is added, another pod can call the Gateway directly and
spoof `X-Forwarded-For`. A hardened deployment should allow Gateway ingress only from Traefik.

The Gateway handles CORS before rate-limit or authentication errors are returned. It accepts the
same `http://localhost:*` and `https://*.vercel.app` origin patterns as the backend and exposes
trace, rate-limit, and retry headers to browser clients.

### Correlated structured application logs

Compose and k3s set `CONSOLE_LOG_STRUCTURED_FORMAT=ecs` for the application containers. Spring
Boot therefore writes one JSON object per line and uses `spring.application.name` as
`service.name`. Direct `spring-boot:run` commands keep the human-readable console format unless
the same environment variable is exported explicitly.

The Gateway creates a new `X-Trace-Id` for every request and writes one `http_request` access event
for every `/api` response, including responses rejected before proxying. The backend validates the
forwarded UUID, adds it to MDC for all logs produced while handling the request, returns the same
header, and writes its own completion event. A request accepted by the Gateway can therefore be
found in both services with one `trace.id`; a Gateway rejection has no backend event because it
never reaches the backend.

HTTP completion events expose only operational metadata: `trace.id`, `http.request.method`,
`url.path`, `http.response.status_code`, `event.duration`, and `event.outcome`. Query strings,
request and response bodies, authorization headers, JWTs, client addresses, and user data are not
logged. The first rejected request in a rate-limit window also emits a `rate_limit_rejected`
warning, while the access event records every individual `429` response.

Useful JSON-log queries:

```bash
kubectl logs deployment/api-gateway -n omnibus \
  | jq -c 'select(.event.action == "http_request")'
kubectl logs deployment/backend -n omnibus \
  | jq -c 'select(.trace.id == "replace-with-response-trace-id")'
kubectl logs deployment/api-gateway -n omnibus \
  | jq -c 'select(.http.response.status_code == 429)'
```

These logs are already suitable for a later Fluent Bit → Elasticsearch pipeline. That pipeline is
not required for normal application startup and is deliberately kept out of this lightweight
deployment slice.

### Backend autoscaling and Gateway shielding demo

The k3s deployment applies an `autoscaling/v2` HPA to the backend Deployment. It keeps one backend
pod while idle, targets 30% of the container's existing `250m` CPU request, and can scale to three
pods. Scale-up can double the current replica count every 15 seconds. Scale-down waits five minutes
and then removes no more than one pod per minute, leaving the scaled topology visible after the
load stops. The backend Deployment intentionally omits `spec.replicas` so subsequent applies do not
fight the HPA.

The HPA uses the resource metrics API. k3s normally packages Metrics Server, but it can be disabled;
the deployment pipeline therefore stops before changing the namespace if
`v1beta1.metrics.k8s.io` is not Available. Check the cluster before a demonstration:

```bash
kubectl get apiservice v1beta1.metrics.k8s.io
kubectl get hpa/backend -n omnibus
kubectl top pods -n omnibus -l app=backend
kubectl get deployment/api-gateway deployment/backend -n omnibus
```

Start only when the Gateway is stable at exactly one Ready replica and the backend has returned to
one Ready replica. The Gateway cannot be autoscaled safely yet: each process owns an independent
fixed-window limiter, so two Gateway pods would double the effective client quota. Use one load
generator behind one client IP, do not roll out the Gateway during the run, and avoid other API
traffic from that IP. The default acceptance counts also require a fresh five-minute rate-limit
window. Wait for the previous `Retry-After` period, or restart the isolated teaching Gateway once
before the run and wait for its rollout to finish.

The demonstration script is deliberately guarded against accidental remote traffic. Pass the
public Trip Search endpoint and explicitly acknowledge a non-loopback target:

```bash
./scripts/demo-hpa-rate-limit.sh \
  --endpoint "https://${INGRESS_HOST}/api/trips/search" \
  --allow-remote
```

The script performs read-only public searches and does not modify Kubernetes objects or database
records. It first verifies Metrics Server, an active HPA, one stable Gateway, and two idle CPU
samples while the backend remains at one stable replica. It then executes two phases from the same
process and client IP:

1. The first 5,000 requests are paced over at least 90 seconds. Every request uses a unique,
   normalized `fromCity`, so it misses the 512-entry local Caffeine cache and reaches the existing
   PostgreSQL search rather than manufacturing load with a special endpoint. An unknown city
   legitimately returns an empty `200` response, so demo records are not required.
2. The next 15,000 requests are sent without pacing. The single Gateway has already consumed the
   client quota, returns `429`, and prevents those requests from reaching the backend.

While running, the script prints HPA CPU, current replicas, desired replicas, and Ready replicas.
It exits successfully only after observing all 20,000 responses, exactly 5,000 `200` responses,
exactly 15,000 `429` responses, no transport or other HTTP errors, an HPA desire of at least two
replicas, and at least two Ready backend pods. Its final summary is the compact demonstration
evidence. The same state can be inspected independently:

```bash
kubectl get hpa/backend -n omnibus --watch
kubectl get pods -n omnibus -l app=backend --watch
kubectl top pods -n omnibus -l app=backend --containers
kubectl logs deployment/api-gateway -n omnibus \
  | jq -c 'select(.http.response.status_code == 429)'
```

If the status counts differ, the usual cause is a previously consumed quota or concurrent traffic
from the same IP. If HPA desired replicas stay at one, inspect `kubectl describe hpa/backend`, CPU
samples, and node capacity. A very small VM can make the second or third backend pod `Pending`;
the script requires Ready replicas so an unschedulable scale request cannot be presented as a
successful demo. Scaling several pods on one node demonstrates concurrency and orchestration, not
node-level high availability. Every new backend process starts with cold local caches and a unique
CDC consumer group, then uses the existing PostgreSQL authorization fallback until its local
projection is authoritative.

To remove autoscaling rather than merely wait for the normal scale-down window:

```bash
kubectl delete hpa/backend -n omnibus
kubectl scale deployment/backend -n omnibus --replicas=1
```

Reapplying `k8s/backend-hpa.yaml` restores the declared autoscaling policy.

The Gateway verifies JWT signatures without database access. The backend then performs one small
local revocation decision before creating its security context. On the healthy path there is no
per-request PostgreSQL query. Each process snapshots every current account as `ACTIVE` or `BANNED`
after startup and then applies `user` insert, ban, unban, and delete events from the broadcast CDC
topic. A delete becomes a `DELETED` tombstone; a fresh process also replays 24 hours of events,
which is twice the 12-hour JWT lifetime. An ID absent from an authoritative full snapshot is denied,
so a deletion that predates connector installation cannot turn into an allow decision.

The first genuine Debezium heartbeat observed at zero consumer lag triggers the CDC-bootstrap
snapshot. That snapshot briefly takes a PostgreSQL `SHARE` lock on the account table and records a
WAL boundary together with every account state. Retained events strictly before that boundary are
ignored, while an event exactly on the boundary is replayed conservatively because Debezium reports
the start LSN. An old Kafka record therefore cannot overwrite a newer snapshot. The heartbeat that
triggered the snapshot is deliberately not enough to enable cache-only authorization.

The projection becomes authoritative only after a later Debezium heartbeat, when the consumer is
again at the end of both the invalidation and heartbeat partitions and that heartbeat is no more
than 45 seconds old. Until then, and after a malformed event, cache eviction, handler failure,
Kafka outage, stopped Debezium connector, or failed reconciliation, non-revoked IDs use
`existsByIdAndBannedFalse` as a fail-closed fallback. Known banned/deleted IDs are always rejected
without a query. A successful 12-hour reconciliation atomically repairs missed state, advances the
WAL boundary, and waits for a later heartbeat before restoring cache-only mode. Entries live 48
hours so scheduler jitter cannot create a gap.

The implementation relies on monotonically allocated user IDs, 12-hour JWTs, and 24-hour CDC
retention. If any of these assumptions changes, introduce a durable account-access projection
instead of extending the local tombstone lifetime.

The frontend requires Node.js `^20.19.0` or `>=22.12.0`:

```bash
cd frontend
npm ci
npm run lint
npm run audit:prod
npm run build
npm run dev
```

Production frontend builds require `VITE_API_BASE_URL`, including the `/api` suffix.
Configure it in the Vercel project's Production and Preview environments. The Vite build
intentionally fails when the value is absent, preventing a separately hosted client from
sending API calls to its own origin. Merge-request CI supplies
`https://ci-build.invalid/api` only for static build validation. If that artifact will be
deployed, override it with an unprotected, environment-scoped GitLab variable so source
branches can read the public, non-secret URL.

`audit:prod` fails on every unapproved high or critical production advisory. It contains one
exact exception for `GHSA-qwww-vcr4-c8h2`: that React Router advisory affects React Server
Components action handling, while this application is a client-only `BrowserRouter` SPA and does
not enable RSC or server/data-router actions. The exception is URL-specific, so other React Router
or transitive advisories still fail CI and it should be removed when an upstream fixed release is
available.

## GitLab CI/CD variables

Every non-main pipeline builds the API Gateway and Payment Service containers without publishing
them. The main-branch pipeline builds and publishes separate backend, API Gateway, and Payment
Service images. The deploy job fails before changing the cluster unless all of these variables are
non-empty:

- `KUBE_CONFIG`: base64-encoded kubeconfig;
- `DB_USER`, `DB_PASSWORD`;
- `JWT_PRIVATE_KEY_B64`, `JWT_PUBLIC_KEY_B64`;
- `INTERNAL_SYSTEM_TOKEN`: at least 32 random characters, shared only by Core and Payment Service;
- `INGRESS_HOST`: DNS hostname already pointing at the ingress address;
- `TLS_CLUSTER_ISSUER`: installed cert-manager ClusterIssuer name.

The frontend build job accepts `VITE_API_BASE_URL`, the public Gateway URL including
`/api`; otherwise it uses the non-routable validation value described above.

Production deployment jobs share the `k3s-production` resource group and are therefore
serialized. Superseded pipelines are auto-cancelled while their jobs are still
interruptible; once a deployment starts it is deliberately non-interruptible, and the
newer deployment follows it.

The deploy job stores the internal token in a Kubernetes Secret and puts only its SHA-256
fingerprint in the Core and Payment Service pod templates. Rotating the credential therefore
triggers both rollouts even when the same application commit is redeployed; the service-credential
smoke check then expects an authenticated Core lookup to return `404` for a reserved nonexistent ID.

Encode files without embedded newlines:

```bash
base64 < .local/keys/jwt-private.pem | tr -d '\n'
base64 < .local/keys/jwt-public.pem | tr -d '\n'
base64 < /path/to/kubeconfig | tr -d '\n'
```

Store credentials as masked/protected GitLab variables. The deployment renders only the explicit
placeholders in Secret, Deployment, and Ingress templates. All application images are pinned to
`CI_COMMIT_SHA`; no `latest` image is applied to the cluster. Traefik publishes only `/api` through
the API Gateway. The backend and Payment Service remain reachable only through ClusterIP Services,
and both the Gateway and Payment Service receive only `public.pem`, never the JWT private key.

## Health, rollout, and rollback

- Liveness: `/actuator/health/liveness` for Core, Payment Service, and Gateway.
- Backend readiness: `/actuator/health/readiness`; this includes PostgreSQL connectivity, payment
  CDC processing, and the Redis-backed reservation-timeout worker.
- Payment Service readiness: `/actuator/health/readiness`; this includes its isolated schema's
  PostgreSQL connectivity plus the latest `paymentRefundCommands` and `reservationClosures`
  processing results. It is not a direct Ingress target: clients reach it only through the
  Gateway's `/api/payments/**` route. Consumer failures do not enter liveness.
- Revocation projection: the `revocationProjection` component on `/actuator/health` reports
  `LOCAL_PROJECTION` or `POSTGRESQL_FALLBACK`; it is diagnostic and is not part of liveness.
- Gateway readiness: `/actuator/health/readiness`; this checks the Gateway process. The deployment
  pipeline separately sends a public-route request through the Gateway before changing Ingress.
- The container image also defines a liveness `HEALTHCHECK`.

Useful diagnostics:

```bash
kubectl get pods -n omnibus
kubectl get hpa/backend -n omnibus
kubectl describe hpa/backend -n omnibus
kubectl top pods -n omnibus -l app=backend
kubectl describe deployment/backend -n omnibus
kubectl describe deployment/payment-service -n omnibus
kubectl describe deployment/api-gateway -n omnibus
kubectl logs deployment/backend -n omnibus
kubectl logs deployment/payment-service -n omnibus
kubectl logs deployment/api-gateway -n omnibus
kubectl logs statefulset/redis -n omnibus
kubectl logs statefulset/kafka -n omnibus
kubectl logs deployment/debezium-connect -n omnibus
kubectl get job/debezium-register -n omnibus
kubectl rollout status deployment/backend -n omnibus
kubectl rollout status deployment/payment-service -n omnibus
kubectl rollout status deployment/api-gateway -n omnibus
```

Application rollback:

```bash
kubectl rollout undo deployment/backend -n omnibus
kubectl rollout undo deployment/payment-service -n omnibus
kubectl rollout undo deployment/api-gateway -n omnibus
kubectl rollout status deployment/backend -n omnibus
kubectl rollout status deployment/payment-service -n omnibus
kubectl rollout status deployment/api-gateway -n omnibus
```

Rolling back or disabling the Payment Service leaves its additive `payment_service` schema in
PostgreSQL. Retain that schema so completed payments and refund idempotency records remain
auditable; schema removal is a separate destructive operation and is not part of application
rollback.

The Redis StatefulSet and PVC are also additive and can remain during an application rollback.
However, this release changes Debezium routing for `public.reservation`: those records move from
`omnibus.cache-invalidation` to `omnibus.reservations`. A rollback to a Core image that does not
subscribe to the reservations topic must restore the previous connector configuration as well.
Until then, the 30-second Trip Search TTL still bounds stale display, but reservation changes no
longer trigger immediate invalidation in that old image. Do not delete the Redis PVC as part of a
normal rollback; pending deadlines are harmless and the current version rebuilds them from
PostgreSQL when redeployed.

If the first Gateway release must be bypassed before it has usable revision history, temporarily
restore the previous direct-backend route:

```bash
kubectl patch ingress backend-ingress -n omnibus --type=json \
  -p='[{"op":"replace","path":"/spec/rules/0/http/paths/0/backend/service/name","value":"backend"}]'
```

This emergency path retains backend JWT authorization but loses Gateway rate limiting and trace
generation. Run the deployment pipeline again after fixing the Gateway so the normal route is
restored only after both application rollouts complete.

The Gateway has one steady-state replica. A rolling update preserves API availability but may
briefly run two pods with independent quotas, and replacement pods start with empty rate-limit
state. Do not roll out the Gateway during a rate-limit demonstration. Move the limiter to Redis
before making the Gateway permanently multi-replica.

Flyway migrations run during backend startup. Take a PostgreSQL backup before deploying schema
changes:

```bash
kubectl exec -n omnibus statefulset/postgres -- \
  sh -ec 'pg_dump -U "$POSTGRES_USER" "$POSTGRES_DB"' > omnibus-backup.sql
```

The supplied PostgreSQL StatefulSet uses a single `local-path` volume. It is suitable for the
documented single-node k3s deployment, but it is not a highly available database or a backup
strategy. The same limitation applies to the one-broker Kafka StatefulSet and its 2 GiB
`local-path` volume and to the single Redis StatefulSet. Redis deadline data does not require a
separate backup because Core reconstructs it from pending PostgreSQL reservations at startup.

## Key rotation

Generate a new pair, update both GitLab variables, and deploy Core, Payment Service, and Gateway
together. If the deployment retries the same commit SHA, explicitly restart all three applications
after the Secret has been updated because the processes load their keys only during startup:

```bash
kubectl rollout restart deployment/backend deployment/payment-service deployment/api-gateway -n omnibus
kubectl rollout status deployment/backend -n omnibus
kubectl rollout status deployment/payment-service -n omnibus
kubectl rollout status deployment/api-gateway -n omnibus
```

They currently verify with one public key, so rotation invalidates existing sessions and users must
sign in again. Never copy the test fixture key into Compose, k3s, Railway, or another hosted
environment.
