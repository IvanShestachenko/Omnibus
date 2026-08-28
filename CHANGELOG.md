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

Tags `v0.1.0` through `v0.4.0` were applied retrospectively to the merge commits that closed each
development phase, so the module `pom.xml` files at those commits still read `0.0.1-SNAPSHOT`.
Versions are carried in the build descriptors from `v0.9.0` onward.

---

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

## [0.2.0] — 2026-04-20

### Added
- React single-page client running against the live backend with no mock data: search, booking,
  reservation management, and profile pages.

## [0.1.0] — 2026-03-19

### Added
- Core booking monolith: JWT authentication and role model, terminals, routes, buses, trips,
  segment-based trip search, reservations, and passenger manifests.
- PostgreSQL schema owned by Flyway migrations.
