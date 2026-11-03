# Changelog

All notable changes to this project are documented here.

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and the project uses
[Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## Versioning policy

`MAJOR.MINOR.PATCH`, applied to the repository as a whole. The three Maven modules
(`bus2holiday`, `api-gateway`, `payment-service`) and the frontend package share one version, so a
tag identifies a state of the entire system rather than of a single deployable.

- **MAJOR** — incompatible change to a public HTTP contract or to the database schema that cannot
  be rolled back by a Flyway `undo`.
- **MINOR** — new capability, new service, or an internal architectural change that keeps existing
  clients working.
- **PATCH** — bug fix or configuration change with no contract impact.

Every version is an annotated Git tag named `vMAJOR.MINOR.PATCH`, applied to the integration commit
on `dev` that closes the release, and promoted to `main` by the usual merge. The CI `release` job
turns each tag into a GitLab Release.

Everything below `v0.9.0` was tagged retrospectively, when the release process was introduced: the
tags mark the commits that actually closed each phase, but they were created in one pass rather
than at the time. The module `pom.xml` files at those commits therefore still read
`0.0.1-SNAPSHOT`; versions are carried in the build descriptors from `v0.9.0` onward.

---

## [0.13.1] — 2026-11-03

### Fixed
- `deploy-oracle` extracted each release over the previous tree on the demo host, so files removed
  from Git stayed there and still reached the image builds. v0.13.0 was never deployed: Payment
  Service did not compile because `MockPaymentGateway.java`, which that release moved to test
  sources, was still in `payment-service/src/main`. The job now deletes the source directories the
  builds read (`src`, `gateway/src`, `payment-service/src`, `frontend/src`, `frontend/public`)
  before extracting; `.env`, `.local/` and the rest of the host tree are left alone.

---

## [0.13.0] — 2026-11-03

### Added
- Card payments through Stripe. Payment Service gets `StripePaymentGateway` (PaymentIntents API,
  pinned `Stripe-Version`, an idempotency key on every write), chosen with
  `PAYMENT_GATEWAY_PROVIDER=stripe|none`. With `stripe`, the payment step collects the card with
  Stripe's Payment Element, 3-D Secure runs in the browser, and `/confirm` reads the result from
  Stripe before the existing CDC settlement confirms the booking.
- `POST /api/payments/webhooks/stripe` records the outcome of a payment whose browser never came
  back. It is authenticated by `Stripe-Signature` (HMAC-SHA256 with `STRIPE_WEBHOOK_SECRET`,
  five-minute tolerance) instead of a JWT, handles `payment_intent.succeeded`, `payment_failed`,
  `canceled` and `created`, and is idempotent per event ID through
  `payment_service.processed_stripe_events` (Flyway V3). Without the secret it answers
  `503 WEBHOOK_NOT_CONFIGURED`.
- Payment Service's first tests: 63 unit tests over the Stripe adapter, the not-configured guard,
  provider selection and the webhook handling.

### Changed
- The default provider is `none` in Compose and k3s. `GET /api/payments/config` then answers
  `{"enabled": false}`, the payment step says that online payment is not set up and nothing will be
  charged, and `POST /api/payments` is refused with `503 PAYMENT_NOT_CONFIGURED` before anything is
  stored. A deployment without Stripe keys cannot take payments.
- Our Fleet shows an inline SVG seating plan built from the fleet's seat layout (53 seats in 2+2, a
  panoramic front row, a WC and a middle door) instead of a 40.7 MB third-party walkaround video.
- The hero paints a still frame first (AVIF/WebP with `srcset`, preloaded on `/` only) and loads the
  WebGL layers after it; the logo is an animated inline SVG instead of a 797 KB PNG, with the
  animation off under `prefers-reduced-motion`. On the home page, simulated mobile LCP went from 6.46 s to 2.20 s and
  CLS from 0.73 to 0.
- The home page keeps to what the system backs: its statistics are counted from the public
  `/routes` and `/terminals` endpoints, "Popular Trips" is "Featured Trips" because the list is
  hand-picked, and "Why Choose Omnibus" describes what booking actually does.

### Removed
- The teaching payment scenarios (successful, declined with 402, timeout and retry). The mock
  provider lives in test sources only.
- Claims nothing in the system backs: the invented travel statistics, the Capital Explorer free-trip
  offer, real-time tracking, and the Wi-Fi, USB and power outlet, adjustable seat and climate
  control badges on the home page, search results and trip details.

### Security
- axios 1.20.0, follow-redirects 1.16.2 and zod 4.6.7 clear the high advisories that
  `npm run audit:prod` reported.

### Not verified
- Stripe has not been run with real test-mode keys: the Payment Element, `confirmPayment`, 3-D
  Secure and a real webhook delivery still need a manual pass. Demo payments stored with `mock_pi_*`
  IDs count as invalid under Stripe.

---

## [0.12.2] — 2026-09-02

### Added
- A lightweight `docker-compose.lite.yml` stack for local development that omits Kafka,
  Debezium Connect, and Elasticsearch to keep memory usage below 1 GB.

### Fixed
- The initial `DatabaseSeeder` generated an `OutOfMemoryError` on low-memory environments by
  allocating new `ObjectMapper` instances inside nested seat and trip loops. Parsed layouts and
  panoramic categories are now cached per bus.
- The journey timeline on the Trip Details page could cause station names and dates to overflow
  the card boundaries when long text was centered without padding constraints.

---

## [0.12.1] — 2026-09-01

### Fixed
- The CI `release` job never found a version's notes, so every GitLab Release since the process was
  introduced was published with the "No CHANGELOG entry" fallback. Inside an awk string literal
  `\[` collapses to `[`, which turned the header pattern into a character class instead of a
  literal bracket; the string now escapes the backslash so the regex sees `\[`.
- The Postman collection could not get past authentication. Both login requests stored
  `jsonData.token`, but the login response carries `accessToken`, so every token variable held
  `undefined` and each authenticated request answered `401`. The route folder also sent an admin
  token to endpoints that require `ROLE_SUPER_ADMIN`, and signed in as an address the demo dataset
  never creates — administrative accounts come from `ADMIN_BOOTSTRAP_*`, so those credentials are
  variables now, alongside a SuperAdmin login of their own.

### Added
- Postman coverage for the endpoints the demonstration actually uses: terminals, trip search, trip
  details, and available seats as an unauthenticated folder, plus ban and unban — including the
  check that a ban refuses an already-issued token, which is the revocation projection observable
  from a client. Trip search computes its date in a pre-request script so the request stays inside
  the three-month search window whenever it runs.

### Docs
- The README endpoint tables are grouped by the authority the code requires. Route mutations are
  `ROLE_SUPER_ADMIN`, creating a reservation needs `ROLE_PASSENGER` or `ROLE_ADMIN`, ownership is
  enforced inside the handlers rather than by an annotation, and the previously undocumented
  endpoints — `GET /api/trips`, `/api/routes/popular`, ban/unban, and the internal
  booking-eligibility call — are listed. The roles table names the four real roles and the
  `ROLE_SYSTEM` authority used between services.
- A Specification Coverage section states which specified modules are implemented, which are
  substituted, and which are absent, with the reasoning: the finished modules are the ones whose
  difficulty is distributed, while Trip Execution and the notification worker would have been
  templating over mechanisms that already exist.

---

## [0.12.0] — 2026-09-01

### Added
- Indexes for the seat-occupancy lookup, the most frequent read in the system. PostgreSQL does not
  index foreign keys on its own, so both sides of the `reservation_passenger` → `reservation` join
  were unindexed and every search result, seat map, and booking attempt fell back to a parallel
  sequential scan over both tables. Measured on 500,000 reservations, the occupancy query drops from
  59 ms and 18,600 shared buffers to 1.1 ms and 326 — a bitmap index scan feeding an index-only scan.
  The seat number is carried in the second index, so the single-seat availability check under the
  advisory lock is answered without touching the heap.

### Removed
- `booked_segment`. The table was created by the initial schema and never written to: segments are
  derived from the `origin_route_stop_id` / `target_route_stop_id` pair added to `reservation` in V3,
  and no entity, query, or Debezium capture list referenced it.

---

## [0.11.6] — 2026-09-01

### Fixed
- The seat map no longer merges a leftover seat into the last full row. That made the merged row
  wider than every other row on its aisle-heavy side, so it stuck out past the rest of the bus
  body. The leftover seat is simply omitted now, and every row has a uniform seat count.

---

## [0.11.5] — 2026-09-01

### Fixed
- The seat map's rounded card now clips its content instead of letting the last row's corner
  seat poke past the curve — the border-radius was larger than the container's padding.

---

## [0.11.4] — 2026-09-01

### Docs
- Align the project report with the deployed Core, Payment Service, API Gateway, Redis, Kafka,
  Debezium, Compose, and k3s architecture.
- Make the Oracle HTTPS deployment the canonical live demo, publish working seeded credentials,
  and document the rebuild requirement for separately hosted Vite clients.
- Correct the Oracle network guide for ports 80 and 443, `PUBLIC_HOSTNAME`, CORS, certificate
  persistence, and trusted-proxy rate limiting.
- Point Core-specific reservation-timeout and payment-CDC health diagnostics at the direct Core
  port, and document the current boundary of trace correlation.

---

## [0.11.3] — 2026-09-01

### Fixed
- The bus seat map's aisle now stays a straight column for every row. A row with an uneven seat
  count (the merged leftover-seat row from 0.11.2) previously split its two halves with equal
  width regardless of content, so the heavier side overflowed instead of fitting.

### Changed
- The Oracle demo host now deploys from CI on release tags instead of by hand.

---

## [0.11.2] — 2026-08-31

### Fixed
- The bus seat map now shows a real aisle between the left and right seat pairs instead of a flat,
  cramped grid, and a lone leftover seat from an uneven seats-per-row split no longer renders as an
  orphan single-seat row at the back of the bus.

### Docs
- Point the live demo link at the self-hosted deployment.

---

## [0.11.1] — 2026-08-31

### Added
- Opt-in Elasticsearch log aggregation and the Kibana data view/dashboard that reads it, provisioned
  on startup.
- SuperAdmin bootstrap: an empty database gets its first SuperAdmin account created automatically
  instead of requiring a manual seed.
- Requests are now attributed to the controller that served them, so the aggregated logs can be
  filtered by endpoint.
- The demo host is now served over HTTPS.

### Fixed
- The Reservations page now loads the shared dashboard layout stylesheet it depends on, instead of
  relying on it having already been fetched by a prior visit to Profile. Landing on `/reservations`
  directly no longer renders an unstyled, left-aligned page.
- Unknown API routes now answer `404` instead of `500`.
- Filebeat aggregation now keys off the ECS fields the services actually emit.
- The Debezium registration job in CI now outlives its own pipeline timeout instead of racing it.

### Docs
- Javadoc extended to the security chains, the CDC consumer, payment persistence, trip search,
  payment completion, and the revocation cache.
- Author identities canonicalised via `.mailmap`.

---

## [0.11.0] — 2026-08-29

### Added
- Opt-in log aggregation: Elasticsearch, Kibana, and a Filebeat collector. The services already
  emit Elastic Common Schema JSON, so collection preserves the application's own fields and a
  request can be followed across the Gateway, Core, and Payment Service by its `trace.id`.
- The Kibana data view and a dashboard are imported on startup, so the stack is something you open
  rather than something you configure.
- Javadoc on the classes carrying architectural decisions — the leased timeout queue, two-phase
  payment, ordered seat locking, CDC payment settlement, the revocation cache, and rate limiting —
  each stating why it was built that way and naming the pattern it implements.
- A README section documenting the ten design patterns present in the code, with locations, and
  the base data an empty database needs.

### Fixed
- Dashboard panels aggregated on `.keyword` subfields that Filebeat's ECS template does not
  create, so they rendered empty despite a successful import.

## [0.10.0] — 2026-08-29

### Added
- A `HandlerInterceptor` that attributes each request to the controller method that served it.
  The access-log filter runs before Spring MVC resolves a handler and can only report the raw URL,
  so latency and error rates were not groupable per endpoint once a path contained identifiers.
- An opt-in runner that creates the first SuperAdmin on an empty database. Every administrative
  endpoint requires `ROLE_ADMIN` and public registration only ever produces a Passenger, so a
  freshly migrated database had no route into the administrative surface.

### Fixed
- Unknown routes answer 404 and unsupported verbs 405 with an `Allow` header, instead of 500 with
  a stack trace logged at ERROR. Spring reports both as exceptions, and both fell into the
  handler's catch-all.

## [0.9.1] — 2026-08-29

Release process and repository hygiene. No runtime behaviour changes.

### Added
- `CHANGELOG.md`, a documented versioning policy, and a CI `release` job that turns each tag into
  a GitLab Release — a tag alone does not populate the Releases page.
- `.mailmap`, collapsing eight author identities onto the two people who wrote the project so
  `git shortlog` and GitLab's contributor graph attribute work correctly.
- `docs/DEPLOYMENT-ORACLE.md` describing the demonstration host, including the two firewall layers
  traffic has to pass.

### Fixed
- The k3s deployment job is manual. Its runner lives on a developer laptop, so with that machine
  off the job sat in `pending` until the pipeline was marked failed, reporting a runner outage as
  a failure of the commit.

## [0.9.0] — 2026-08-22

Release candidate for the semester submission. The Payment Service moves onto the public path and
the system gains a production deployment.

### Added
- Production frontend image: Vite builds the client, Caddy serves it and reverse-proxies `/api`
  to the Gateway, so browser traffic uses a single origin.
- Compose profiles `dev` (Vite hot reload) and `prod` (built client behind Caddy).
- Deployment to Oracle Cloud Infrastructure — see [docs/DEPLOYMENT-ORACLE.md](docs/DEPLOYMENT-ORACLE.md).

### Changed
- The Gateway routes `/api/payments` and `/api/payments/**` to the Payment Service ahead of the
  catch-all Core route, ending the service's dark-deployment phase.
- The frontend uses the two-phase payment flow (initiate, then confirm) against the Payment
  Service instead of the Core Backend.
- CORS origin patterns are read from `CORS_ALLOWED_ORIGINS` instead of being hardcoded in three
  classes. Spring rejects an unlisted `Origin` with 403 even for same-origin requests, so a
  deployment host has to be listed explicitly.
- `GATEWAY_RATE_LIMIT_TRUSTED_PROXY_HOPS` makes the rate limiter attribute requests to the real
  client when the Gateway runs behind a reverse proxy.

### Removed
- The legacy `POST /api/reservations/{id}/pay` endpoint and the Core `PaymentService` it used.

## [0.4.0] — 2026-08-18

Distributed reliability: the system stops depending on any single process staying alive.

### Added
- Payment completion propagated over Debezium CDC, so a confirmed payment settles its reservation
  asynchronously.
- Settlement receipts and transactional refund commands.
- Redis-backed reservation timeout scheduler with lease-based recovery.
- Reconciliation for both confirmed and cancelled reservations.

## [0.3.0] — 2026-08-13

Extraction of the first microservice, alongside the written system specification.

### Added
- Payment Service: own module, own database schema, own persistence model, mock payment gateway.
- Dark deployment — the service runs and consumes events without serving public traffic.
- System specification, module requirement documents, sequence and component diagrams.

## [0.2.6] — 2026-07-31

Hardening series closing the gaps found once the system ran in production.

### Changed
- Search capacity limits and query performance, account controls, reservation lifecycle,
  database alignment, frontend dependency audit, and frontend session handling.

## [0.2.5] — 2026-07-26

### Added
- GitLab CI deploys to k3s: local runner, kubeconfig and database credentials as protected
  variables, nip.io ingress, generated JWT keypair wired into the pipeline.

## [0.2.4] — 2026-07-25

### Added
- Initial Kubernetes manifests, ahead of the Oracle Cloud VM.

## [0.2.3] — 2026-06-25

### Added
- Vite client published to Vercel against the deployed backend — the first public surface.

## [0.2.2] — 2026-06-10

### Added
- Client authentication: login and registration pages, React context for auth state and currency,
  profile view with browser geolocation.

## [0.2.1] — 2026-06-07

### Added
- Landing page: ParallaxBanner, modular SearchPanel with a local autocomplete cache, statistics
  and fleet sections.

## [0.2.0] — 2026-04-20

### Added
- React single-page client running against the live backend with no mock data: search, booking,
  reservation management, and profile pages.

## [0.1.1] — 2026-03-20

### Added
- React client introduced alongside the backend; CORS folded into the security filter chain.

## [0.1.0] — 2026-03-19

### Added
- Core booking monolith: JWT authentication and role model, terminals, routes, buses, trips,
  segment-based trip search, reservations, and passenger manifests.
- PostgreSQL schema owned by Flyway migrations.

## [0.0.8] — 2026-03-19

Last release still carrying monolith-era shortcuts.

### Fixed
- Removed the DebugController and the hardcoded JWT secret; added validation on the auth endpoints.

## [0.0.7] — 2026-01-20

### Added
- Trip service and controller, completing the monolith's core domain.

## [0.0.6] — 2026-01-05

### Added
- Bus, driver, user, and route CRUD with integration tests and unified error handling.

## [0.0.5] — 2026-01-05

### Added
- In-monolith payment simulation, superseded in `0.3.0` by the extracted Payment Service.

## [0.0.4] — 2026-01-04

### Added
- Secured reservation API: DTOs, refined service logic, integration tests.

## [0.0.3] — 2025-12-29

### Added
- Stateless JWT filter chain, UserDetails model, login and register endpoints.

## [0.0.2] — 2025-11-10

### Added
- First domain: JPA entities, Flyway migrations, DAO interfaces, and the seat-availability logic
  of ReservationService under passing tests.

## [0.0.1] — 2025-09-29

### Added
- Spring Boot skeleton, repository layout, pre-commit hooks.
