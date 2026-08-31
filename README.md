# Omnibus — Enterprise Bus Transportation System

## Live Demo

**[https://omnibus.79.72.58.230.nip.io](https://omnibus.79.72.58.230.nip.io)** — the full system,
client and API together.

A seeded demo passenger is available for testing:
- **Email:** `user.1@omnibus.com`
- **Password:** `password123`

The demo account is shared, so registering a fresh Passenger is preferable for an isolated booking
and payment walkthrough.

### Where this runs

Oracle Cloud Infrastructure, `VM.Standard.A1.Flex` — an Ampere ARM64 instance (4 OCPU, 24 GB) on
the Always Free tier, in `eu-madrid-1`, running Ubuntu 22.04. Every part of the system is on that
one host under Docker Compose: the built React client, Caddy, the API Gateway, the Core Backend,
the Payment Service, PostgreSQL, Redis, Kafka, and Debezium.

Caddy serves the client and reverse-proxies `/api` to the Gateway, so the browser talks to a single
origin and no cross-origin request is involved. It also holds a Let's Encrypt certificate: the
hostname comes from [nip.io](https://nip.io), which resolves `<anything>.<ip>.nip.io` to that IP,
giving the instance a certifiable name without owning a domain — a certificate cannot be issued for
a bare address.

Only 80 and 443 are reachable from the internet; the Gateway, both services, the database, and the
log stack stay on loopback. Deployment details are in
[docs/DEPLOYMENT-ORACLE.md](docs/DEPLOYMENT-ORACLE.md).

The self-hosted origin above is the canonical demo. A client-only Vercel deployment is possible,
but it must be built with
`VITE_API_BASE_URL=https://omnibus.79.72.58.230.nip.io/api`. The value is compiled into the bundle,
so an older Vercel artifact must be rebuilt with the cache disabled before it can be advertised as
a working demo.

![Omnibus Application Interface](frontend/src/assets/screenshots/image_2026-06-20_03-29-51.png)

---

## Table of Contents
1. [Live Demo](#live-demo)
2. [Table of Contents](#table-of-contents)
3. [Project Goal and Motivation](#project-goal-and-motivation)
4. [Technology Stack](#technology-stack)
5. [Project Structure](#project-structure)
6. [Getting Started and Local Development](#getting-started-and-local-development)
7. [Frontend Client Flow (Functional Description)](#frontend-client-flow-functional-description)
8. [Key Backend Features](#key-backend-features)
9. [Security](#security)
10. [System Roles](#system-roles)
11. [API Endpoints](#api-endpoints)
12. [Testing](#testing)
13. [Layered Architecture of Backend Core](#layered-architecture-of-backend-core)
14. [Specification Coverage](#specification-coverage)
15. [Current Architecture and Roadmap](#current-architecture-and-roadmap)
16. [Log Aggregation (Elasticsearch)](#log-aggregation-elasticsearch)
17. [Design Patterns](#design-patterns)
18. [Operations](#operations)
19. [Versioning and Releases](#versioning-and-releases)
20. [Screenshots](#screenshots)
21. [Authors](#authors)

---

## Project Goal and Motivation

The goal of this semester project is to **design and implement an enterprise information system** for a bus transportation company (inspired by FlixBus). 

This project is built around a live, complex search and booking algorithm for trip segments (resolving routes, trips, reservations, and passenger manifests on the backend). The frontend was developed to serve as a premium presentation layer, communicating directly with the live Java Spring Boot server and PostgreSQL database, utilizing zero local mock data. 

---

## Technology Stack

### Backend
| Technology | Version | Purpose |
|---|---|---|
| **Java** | 21 | Core language |
| **Spring Boot** | 3.5.6 | Application framework |
| **Spring Security** | 6.x | JWT authentication & authorization |
| **JPA / Hibernate** | 6.6 | ORM with native PostgreSQL enum support |
| **PostgreSQL** | 15 | Primary database |
| **Flyway** | 11.x | Versioned database schema migrations |
| **Caffeine** | Spring Boot managed | Per-pod Trip Search and account-state caches |
| **Redis** | 7.2 | Durable distributed reservation deadline queue |
| **Kafka** | 4.1.2 | Broadcast transport for cache invalidation |
| **Debezium** | 3.5.2.Final | PostgreSQL WAL change-data capture |
| **Lombok** | 1.18 | Boilerplate reduction |
| **JUnit 5 + Mockito** | 5.12 | Unit testing |
| **Testcontainers** | 1.21 | Integration tests with real PostgreSQL |

### Frontend
| Technology | Version | Purpose |
|---|---|---|
| **React** | 19.x | UI framework |
| **TypeScript** | 5.9 | Type safety |
| **Vite** | 7.x | Build tooling & dev server |
| **React Router** | 7.x | Client-side routing |
| **Axios** | — | HTTP client |

---

## Project Structure

```
nss/
├── src/main/java/cz/cvut/ear/bus2holiday/
│   ├── config/              # Security, CORS, JWT filter configuration
│   ├── controller/          # REST controllers
│   ├── dao/                 # JPA repositories (Spring Data)
│   ├── dto/
│   │   ├── mapper/          # Entity ↔ DTO mapping
│   │   ├── request/         # Inbound request DTOs
│   │   └── response/        # Outbound response DTOs
│   ├── exception/           # Global exception handling (GlobalExceptionHandler)
│   ├── model/               # JPA entities (Reservation, ReservationPassenger, Terminal...)
│   │   └── enums/           # Enumerations (UserRole, TripStatus, BusStatus, ...)
│   ├── security/            # RS256 issuer/verifier, SecurityUtils, UserDetailsService
│   ├── service/             # Business logic layer
│   └── utils/               # Utility helpers
├── src/main/resources/
│   ├── application.yml           # Main runtime configuration
│   ├── application-demo.yml      # Explicit opt-in for synthetic demo data
│   ├── db/migration/             # Flyway schema history
│   └── data.sql                  # Demo-only base data
├── src/test/                     # Backend tests
│   ├── java/.../                 # Integration & unit tests (Testcontainers)
│   └── resources/                # Test-specific properties
├── frontend/                     # React Single Page Application (SPA)
│   ├── src/
│   │   ├── api/                  # Axios API client & endpoints
│   │   ├── assets/               # Static media assets (logos, fleet walkaround video, screenshots)
│   │   ├── components/           # UI Components
│   │   │   ├── common/           # Button, Card, Input, OfflineAlert, ParallaxBanner, SearchPanel
│   │   │   └── layout/           # Header, Footer
│   │   ├── context/              # React Context stores (AuthContext, CurrencyContext)
│   │   ├── pages/                # Application pages (HomePage, SearchPage, TripDetailsPage...)
│   │   ├── utils/                # Geolocation, OOP patterns, helper utilities
│   │   ├── App.tsx               # App routing and layout wrap
│   │   ├── index.css             # Main CSS variables and styling overrides
│   │   └── main.tsx              # React client DOM entry point
│   ├── vite.config.ts            # Vite compiler configuration
│   └── package.json              # Frontend dependencies and run scripts
├── deploy/debezium/              # PostgreSQL CDC connector configuration
├── k8s/                          # k3s runtime manifests
├── docker-compose.yml            # Full local stack: frontend, gateway, backend, payment, infra
├── Dockerfile                    # Backend Docker build instructions
└── pom.xml                       # Maven build descriptor
```

---

## Getting Started and Local Development

### Prerequisites
- **Java 21**
- **Node.js `^20.19.0` or `>=22.12.0`**
- **Docker with the Compose plugin** (recommended) or a local PostgreSQL 15 instance
- **OpenSSL** for generating a local JWT keypair

---

### Option A — Docker Compose (Recommended)

Brings up the whole stack in one command: PostgreSQL, Redis, single-node Kafka, Debezium
Connect, the Core Backend, the Payment Service, the API Gateway, and the Vite frontend.

**1. Generate a local JWT keypair:**
```bash
mkdir -p .local/keys
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072 \
  -out .local/keys/jwt-private.pem
openssl pkey -in .local/keys/jwt-private.pem -pubout \
  -out .local/keys/jwt-public.pem
chmod 0600 .local/keys/jwt-private.pem
```

**2. Create `.env` from the template and fill in the two secrets:**
```bash
cp .env.example .env
openssl rand -hex 16   # -> POSTGRES_PASSWORD
openssl rand -hex 32   # -> INTERNAL_SYSTEM_TOKEN
```

**3. Start everything:**
```bash
docker compose up --build
```

| Surface | URL | Notes |
|---------|-----|-------|
| Frontend | http://localhost:5173 | Vite dev server, hot reload from your working tree |
| API Gateway | http://localhost:8080 | The only entry point the frontend uses |
| Core Backend | http://localhost:8081 | Loopback-only, for probing during testing |
| Payment Service | http://localhost:8082 | Loopback-only direct probe; browser traffic uses the Gateway |
| Debezium Connect | http://localhost:8083 | Connector status and CDC troubleshooting |

The Gateway gives `/api/payments` and `/api/payments/**` a higher-priority route to the Payment
Service, then sends the remaining `/api/**` traffic to Core. The browser uses the same Gateway
origin for both services. Payment endpoints require a passenger JWT and the Payment Service
validates its signature again; direct port `8082` is kept only for local diagnostics.

`.env`, `.env.*`, and `.local/` are ignored by Git. Compose mounts the PEM files as
read-only secrets; no signing key is included in the image or application JAR.

`SPRING_PROFILES_ACTIVE=demo` in `.env.example` loads the synthetic dataset so there are
trips to search and book immediately. Drop it for an empty, migration-only schema.

#### Base data for a new database: the first administrator

Flyway creates the schema but no accounts, and public registration only ever produces a Passenger —
so a freshly migrated database has no way into any `ROLE_ADMIN` endpoint. Set these two values
before the first start to have the Core Backend create the initial SuperAdmin:

```
ADMIN_BOOTSTRAP_EMAIL=admin@your-domain.example
ADMIN_BOOTSTRAP_PASSWORD=<at least 12 characters>
```

Sign in with them, change the password through the profile endpoint, then clear both values from
`.env`. Leaving them set is not dangerous — the runner does nothing when a SuperAdmin already
exists, and it refuses to promote an address that belongs to another account — but the credentials
have no reason to remain in the environment.

The account is created by
[`SuperAdminBootstrap`](src/main/java/cz/cvut/ear/bus2holiday/config/SuperAdminBootstrap.java) and
logs a warning on the run that creates it. With no credentials configured the runner is a no-op,
which is why the demo dataset ships without an administrator.

The frontend service bind-mounts `./frontend` and keeps `node_modules` in a named volume, so
the container never picks up host-platform rollup/esbuild binaries. After changing
dependencies, refresh it with `docker compose run --rm frontend npm ci`.

---

### Option B — Local Development Setup

#### 1. Database Setup

Create a local PostgreSQL database:
```sql
CREATE DATABASE bus2holiday;
```

#### 2. Backend Config & Run

Configure the process environment. JWT values are Spring resource locations, not inline
key material:

```bash
export SPRING_DATASOURCE_URL='jdbc:postgresql://localhost:5432/bus2holiday'
export SPRING_DATASOURCE_USERNAME='YOUR_USER'
export SPRING_DATASOURCE_PASSWORD='YOUR_PASSWORD'
export JWT_PRIVATE_KEY="file:$PWD/.local/keys/jwt-private.pem"
export JWT_PUBLIC_KEY="file:$PWD/.local/keys/jwt-public.pem"
```

Then run:
```bash
./mvnw spring-boot:run
# Backend: http://localhost:8081
```

Flyway owns the schema and runs all pending migrations before Hibernate validates the
mapping. The default profile does not load demo records. To explicitly create the large
synthetic dataset, add `SPRING_PROFILES_ACTIVE=demo`; this enables both `data.sql` and
`DatabaseSeeder` and must not be used in production.

#### 3. Frontend Setup & Run

```bash
cd frontend
npm ci
npm run dev
# Frontend: http://localhost:5173
```

---

### Option C — GitLab CI and k3s Deployment

The repository's production path builds separate backend, Payment Service, and API Gateway images
in GitLab CI, tags all Deployments with the exact commit SHA, and applies the manifests in `k8s/`
to the single-node k3s environment. Traefik exposes only `/api` through the Gateway; the backend
and Payment Service remain internal ClusterIP services. The frontend pipeline independently lints,
audits, and builds the Vite client. The current public demonstration is deployed separately on
Oracle Cloud with Docker Compose and Caddy; the k3s manifests expose only `/api` and do not deploy
the frontend. A separately hosted frontend must set `VITE_API_BASE_URL` to the public Gateway API
URL, including `/api`. Direct production builds fail instead of silently targeting the frontend
origin when this value is missing. Merge-request CI uses a non-routable `.invalid` URL only to
validate the build; set an unprotected, environment-scoped GitLab variable if its frontend artifact
will be deployed.

The deploy job requires protected GitLab variables for kubeconfig, database credentials, an
internal service token, both base64-encoded RSA PEM files, the ingress hostname, and the
cert-manager ClusterIssuer. It validates every required value before changing the
cluster. See [Operations](docs/OPERATIONS.md) for the complete variable list,
rollout procedure, backup, rollback, and key rotation.

---


## Frontend Client Flow (Functional Description)

### Registration, Geolocation, and Personalization
- **Registration Profile Upload:** During registration, users can upload an avatar image, which supports drag-and-drop actions or standard file dialog selection (implemented via HTML5 File API).
- **Geolocation API Integration:** In the registration form, users can select a country, or click a button to query their physical location automatically using the browser's native Geolocation API. If the returned country is unsupported, a fallback option is selected, and a notice is displayed: *"Your country is not on our list, we do not operate there"*.
- **Country-based Personalization:** The user's country drives homepage trip recommendations, search autocompletes, and defines the default currency. Unregistered guests or users from unsupported countries receive default placeholders.
- **Profile Updates:** The user profile page allows modifying details (avatar, country, names, and phone number, excluding the email address). Toast notifications indicate a successful update *only* if the form data has actually changed compared to the database.

### Homepage, Parallax Banner, and Deferred Media
- **Interactive Parallax Banner:** The homepage banner contains 4 custom-sliced parallax graphic layers moving along trajectories defined by Lissajous curves (elliptical orbits using sine/cosine). Page Visibility API freezes the WebGL canvas animation when the browser tab is inactive to conserve system memory. Because of layer rendering combined with a CSS gradient, the animation takes a brief moment to initialize upon page load.
- **Deferred Video Player:** The fleet walkaround video utilizes a deferred preloader (hooked into window loading), showing the first video frame as a static preview image. The player controls are split: a custom play/pause overlay click area handles actions via JavaScript, while standard HTML5 player controls remain in the passive video area.

### Search Panel, Autocomplete, and Caching
- **Autocomplete suggestions:** Terminal fields show auto-suggestions after typing 2 characters, querying the terminal database.
- **LocalStorage Caching with TTL:** The list of terminals is cached in the browser's `localStorage` with a 24-hour Time-to-Live (TTL) expiration check.
- **Smart suggestions:** Typing a country lists all of its cities and terminals. A city may contain multiple terminals, and users can choose either a city or a specific terminal.
- **Search boundaries:** The trip date search is limited to 3 months forward from the current date (e.g. searching from June allows trips up to the end of September). Passenger inputs are bounded between 1 and 10.
- **Promo Cards:** Homepage popular trip cards and promo discount banners pre-populate the search panel fields when clicked.

### Authentication & Route Authorization
- **Search Availability for Guests:** Unauthenticated users can search and view trip results but must log in or sign up to proceed to checkout.
- **Context-Aware Redirects:** Logging in during a booking flow redirects users back to their active search results. Logging out preserves the current page if public, or redirects to the login screen if the current page requires authentication.
- **Dynamic Header Elements:** The header authentication button toggles between "Sign In" and "Sign Up" dynamically by checking the login state stored in `localStorage`.

### Booking Process, Live Seat Mapping, and Payment Simulation
- **Pre-filled Booking Details:** The booking page pre-fills trip parameters and displays the logged-in user's contact info (immutable email and phone).
- **Dynamic Passenger Inputs:** Booking forms generate passenger details matching the searched passenger count. The first passenger's details are pre-filled with user info and remain editable.
- **Live SVG Seat Map:** Renders an interactive SVG seat layout showing occupied, vacant, and premium seats. Seat configurations (including panoramic seating) are loaded dynamically from a JSON layout mapped to `Bus.seat_layout` from the database. Toast notifications are shown for selections.
- **Dynamic Checkout Pricing:** Booking costs, fees, and surcharges update in real-time in the checkout sidebar card. Incomplete fields or unselected seats prevent moving to payment, auto-scrolling to the missing inputs.
- **Payment Simulation:** The payment screen features a 15-second simulation timer with an option to skip the countdown, which redirects the user to the Reservations page.
- **Session Navigation & Seat Hold Cancellation:** Clicking "Back" in the browser during checkout cancels the reservation hold in the database and returns to the pre-filled booking screen. Clicking "Back" after completing payment and being redirected returns the user directly to the search results (retaining search query parameters), bypassing checkout screens.

### My Reservations & Boarding Pass
- **Reservation lists:** The page shows upcoming and past bookings in `CONFIRMED`, `EXPIRED`, or `COMPLETED` statuses. Un-boarded trips automatically expire.
- **Ticket Cancellation:** Active upcoming bookings can be cancelled, instantly releasing the reserved seats back into the database.
- **Printable Boarding Pass:** "Show Ticket" opens a printable boarding pass detailing terminals, platforms, times, driver name, vehicle model/license plate, passenger seat details, and unique passenger QR codes (encoding only the booking reference and stable seat number).

### Layout Responsiveness
- All pages adapt to various screens (e.g., vertical search layout, headers collapsing into dropdown avatar menus, grid cards reorganizing on mobile).

---

## Key Backend Features

### Live Search & Seat Booking Logic (NSS/EAR)
- **CDC-invalidated search cache:** Final public search responses are cached for 30 seconds in each backend pod. Debezium reads PostgreSQL WAL and broadcasts relevant row changes through Kafka; every pod then clears its own Caffeine cache. Booking still verifies seat availability against PostgreSQL under an advisory lock.
- **Dynamic Surcharges:** Surcharges are calculated dynamically based on time of day, international borders, and premium panoramic seats.
- **Pre-Generated Routes & Occupancy:** The database contains 53 pre-generated routes across Europe with regular schedules for six months and millions of pre-loaded segment bookings. Occupancy ranges from 25% for trips 6 months out to 80% for current-week trips.
- **Immediate Currency Updates:** Changing the preferred currency in the header immediately updates the database (`preferred_currency` column on User) and recalculates all prices site-wide.
- **Advisory locking:** Prevents double-booking under concurrent load by holding PostgreSQL transaction-level advisory locks (`pg_advisory_xact_lock`) on the combination of trip ID and seat number.

---

## Security

- **RS256 JWT tokens** — the backend signs with an externally supplied RSA private
  key and verifies with the matching public key; the default expiration is 12 hours
- **External key material** — production PEM files are mounted at runtime and never
  packaged in the JAR or container image
- **RBAC** — `passenger`, `driver`, `admin`, `super_admin` roles via `@PreAuthorize`, with
  `ROLE_SUPER_ADMIN > ROLE_ADMIN` declared as a Spring Security role hierarchy
- **Method-level security** on all controllers
- **CORS** — configured for `http://localhost:*` and Vercel domains
- **Input validation** — `@Valid` + Bean Validation on all request DTOs
- **Centralized exception handling** — `GlobalExceptionHandler` with consistent error responses

---

## System Roles

A role is the concrete `User` subtype in the JOINED inheritance hierarchy, so an account has exactly
one. `UserDetails` turns it into the authority `ROLE_<subtype>`.

| Role | Authority | Description |
|---|---|---|
| **Passenger** | `ROLE_PASSENGER` | Searches trips, creates and cancels own reservations, pays for tickets. The only role public registration can produce. |
| **Driver** | `ROLE_DRIVER` | Views assigned trips, manages own availability. |
| **Admin** | `ROLE_ADMIN` | Manages trips, buses, drivers, and user accounts, including bans. |
| **SuperAdmin** | `ROLE_SUPER_ADMIN` | Everything an Admin can do, plus routes and route stops. Created by [`SuperAdminBootstrap`](src/main/java/cz/cvut/ear/bus2holiday/config/SuperAdminBootstrap.java) on an empty database. |

`ROLE_SUPER_ADMIN > ROLE_ADMIN` is registered as a `RoleHierarchy`, so a SuperAdmin satisfies every
`hasRole('ROLE_ADMIN')` check without those checks having to name both roles.

Service-to-service calls are separate from all of this: the Payment Service authenticates with the
shared `INTERNAL_SYSTEM_TOKEN` and receives the synthetic authority `ROLE_SYSTEM`, which is the only
thing accepted on `/api/booking/internal/**`.

---

## API Endpoints

Each section states what the endpoint requires **in code**. Because `ROLE_SUPER_ADMIN` inherits from
`ROLE_ADMIN`, everything under *Admin* is open to a SuperAdmin as well; the reverse is not true.

### Public — no authentication
| Method | Endpoint | Description |
|---|---|---|
| `POST` | `/api/auth/login` | Login, returns JWT |
| `POST` | `/api/auth/register` | New user registration — always creates a Passenger |
| `GET` | `/api/trips/search` | Search trips by criteria |
| `GET` | `/api/trips/{id}` | Trip details |
| `GET` | `/api/trips/{id}/available-seats` | Available seats for a trip |
| `GET` | `/api/routes` | All routes |
| `GET` | `/api/routes/popular` | Popular routes for the home page |
| `GET` | `/api/routes/{id}` | Route details with stops |
| `GET` | `/api/terminals` | Retrieve all terminals |

### Any authenticated role
Ownership is enforced inside the handler, not by the annotation: a caller reaching another
account's record gets `403` unless they hold `ROLE_ADMIN`.

| Method | Endpoint | Description |
|---|---|---|
| `GET` | `/api/users/me` | My profile |
| `PUT` | `/api/users/{id}` | Update a profile — own account, or any account for an Admin |
| `GET` | `/api/reservations` | My reservations; the `?userId=` filter is accepted from an Admin only |
| `GET` | `/api/reservations/{id}` | Reservation details — own reservation, or any for an Admin |
| `DELETE` | `/api/reservations/{id}` | Cancel own reservation |
| `GET` | `/api/buses` | List buses |
| `GET` | `/api/buses/{id}` | Bus details |

### Passenger
| Method | Endpoint | Description |
|---|---|---|
| `POST` | `/api/reservations` | Create a reservation — `ROLE_PASSENGER` or `ROLE_ADMIN` |
| `POST` | `/api/payments` | Create or idempotently reuse a provider session |
| `POST` | `/api/payments/confirm` | Read and persist the terminal provider result |

### Driver
| Method | Endpoint | Description |
|---|---|---|
| `GET` | `/api/drivers/me/trips` | My assigned trips — `ROLE_DRIVER` |
| `GET` | `/api/drivers/{id}` | Driver details — `ROLE_DRIVER` or `ROLE_ADMIN` |
| `PATCH` | `/api/drivers/{id}/availability` | Set availability — `ROLE_DRIVER` or `ROLE_ADMIN` |

The bundled provider is a deterministic mock. Use `pm_mock_success`, `pm_mock_decline`, or
`pm_mock_timeout` as `paymentMethodId`; no card data or real money is involved. The timeout method
delays the first response so the UI can lose the response and retry the same initiation safely.

```bash
curl -X POST http://localhost:8080/api/payments \
  -H 'Authorization: Bearer <passenger-jwt>' \
  -H 'Content-Type: application/json' \
  -d '{"reservationId": 42, "paymentMethodId": "pm_mock_success"}'

curl -X POST http://localhost:8080/api/payments/confirm \
  -H 'Authorization: Bearer <passenger-jwt>' \
  -H 'Content-Type: application/json' \
  -d '{"paymentToken": "<token-from-initiation>"}'
```

### Admin
| Method | Endpoint | Description |
|---|---|---|
| `GET` | `/api/trips` | List every trip |
| `POST` | `/api/trips` | Create a trip |
| `PUT/DELETE` | `/api/trips/{id}` | Update / delete a trip |
| `POST` | `/api/buses` | Create a bus |
| `PUT/DELETE` | `/api/buses/{id}` | Update / delete a bus |
| `PATCH` | `/api/buses/{id}/status` | Change bus status |
| `GET/POST` | `/api/drivers` | List / create drivers |
| `PUT` | `/api/drivers/{id}` | Update a driver |
| `GET` | `/api/drivers/{id}/trips` | Trips assigned to a driver |
| `GET` | `/api/users` | List users |
| `GET/DELETE` | `/api/users/{id}` | Get / delete a user |
| `POST` | `/api/users/{id}/ban` | Ban an account |
| `POST` | `/api/users/{id}/unban` | Lift a ban |

### SuperAdmin only
Routes and their stops define the geography every trip is scheduled against, so editing them is
kept above the Admin role.

| Method | Endpoint | Description |
|---|---|---|
| `POST` | `/api/routes` | Create a route |
| `PUT/DELETE` | `/api/routes/{id}` | Update / delete a route |
| `POST` | `/api/routes/{id}/stops` | Add a route stop |
| `DELETE` | `/api/routes/{id}/stops/{stopId}` | Remove a route stop |

### Internal — service-to-service
| Method | Endpoint | Description |
|---|---|---|
| `GET` | `/api/booking/internal/reservations/{id}` | Booking eligibility for the Payment Service — `ROLE_SYSTEM` only, authenticated with `INTERNAL_SYSTEM_TOKEN` |

---

## Testing

```bash
# Run all tests (requires Docker for Testcontainers)
./mvnw test
```

### Test Infrastructure
- **Testcontainers** — each test suite spins up an isolated PostgreSQL 15 container
- `TestContainerConfig` — shared abstract base class with a single static container instance
- `ddl-auto=create-drop` in test profile — clean schema on every context load
- Flyway is intentionally disabled in the current test profile, so these tests do
  not validate the production migration chain
- `preparedStatementCacheQueries=0` — prevents PostgreSQL cached plan errors across contexts
- **`@Transactional`** on all test classes — automatic rollback after each test

### Test Coverage
| Type | Framework | Location |
|---|---|---|
| Unit tests | JUnit 5 + Mockito | `service/` |
| Repository tests | `@Transactional` + EntityManager | `dao/` |
| Controller tests | MockMvc + Testcontainers | `controller/` |
| Service integration | Full Spring context | `service/` |

---

## Layered Architecture of Backend Core

```
┌─────────────┐     ┌───────────────┐     ┌─────────────┐     ┌──────────────┐
│  Frontend   │---->│  Controller   │---->│   Service   │---->│  Repository  │
│  (React)    │<----│  (REST API)   │<----│  (Business) │<----│   (JPA)      │
└─────────────┘     └───────────────┘     └─────────────┘     └──────────────┘
                           │                                         │
                    ┌──────┴──────┐                           ┌──────┴──────┐
                    │  DTO/Mapper │                           │ PostgreSQL  │
                    └─────────────┘                           └─────────────┘
```

- **Controllers** accept and return **DTOs only** — no JPA entities exposed to the API layer
- **Mappers** handle entity ↔ DTO conversion (`UserMapper`, `BusMapper`, `TripMapper`, `ReservationMapper`, etc.)
- **Services** contain all business logic and enforce transactional boundaries
- **Repositories** use Spring Data JPA with custom JPQL queries where needed

---

## Specification Coverage

The system specification in [`spec/`](spec) — the use-case diagram, the per-module requirement
sheets, the sequence diagrams, and the component diagram — describes the full target system. The
implementation does not cover all of it, and the difference is a deliberate choice rather than an
accident of time: the modules that were finished are the ones where the difficulty is *distributed*
— concurrent writes to the same seat, state that has to stay consistent across replicas, an
operation that spans two services and must survive either of them dying mid-way. Each of those was
taken end to end, through the schema, the service, the event transport, and the client. The modules
left out are the ones that would have been CRUD and templating on top of mechanisms that already
exist.

| Specified | Status | Notes |
|---|---|---|
| Trip Search module | **Implemented** | Segment-occupancy resolution in PostgreSQL, per-pod Caffeine cache, CDC invalidation. |
| Booking module | **Implemented** | Per-seat advisory locking, segment overlap rules, distributed ten-minute timeout on Redis. |
| Payment service | **Implemented** | Own schema, two-phase initiate/confirm, idempotent settlement over Kafka, refund outbox. |
| Auth & Identity module | **Implemented** | RS256, role hierarchy, ban propagated to every replica through the CDC revocation projection. |
| Cache & Invalidation module | **Implemented** | Debezium → Kafka, per-pod consumer groups for broadcast, shared group for exactly-once handling. |
| Fleet Management module | **Implemented** | Buses, drivers, and trips as administrative CRUD. |
| Geography & Routing module | **Partially** | Routes and their stops are managed by a SuperAdmin and drive search; terminals are read-only, with no management endpoints. No graph path-finding, so no connections with transfers. |
| Trip Execution module | **Not implemented** | No check-in, boarding, per-stop arrival/departure, or delay reporting. `TripStatus` stays `SCHEDULED / IN_PROGRESS / COMPLETED / CANCELLED`; the driver-facing state machine is roadmap. |
| Notification service | **Not implemented** | No Brevo dispatch and no notification worker. It consumes events the system already publishes, so it adds a template layer rather than a new mechanism. |
| Stripe as payment provider | **Substituted** | A deterministic mock behind the `PaymentGateway` strategy. It reproduces decline, timeout, and late-success-after-cancellation on demand, which a sandbox cannot do reliably; swapping in a real provider is one adapter. |
| Fluent Bit as log collector | **Substituted** | Filebeat. The services already emit Elastic Common Schema JSON, so the collector only has to decode and index it. |
| DDD module decomposition | **Not implemented** | Packages are organised by layer (`controller` / `service` / `dao`), with feature packages for `search`, `reservation`, `messaging`, `security`, and `observability`. The module boundaries in the specification exist on paper, not in the package structure. |

The two service boundaries that do exist were drawn where something is actually paid for them: the
Payment Service has its own schema, its own release cycle, and is the only component that talks to a
provider, while the API Gateway is the only process reachable from outside the cluster. Everything
else shares aggregates with its neighbours, and splitting it across processes would have bought
distributed transactions in exchange for a nicer diagram.

---

## Current Architecture and Roadmap

![Component Diagram - microservices, Caffeine in-memory cache](Component%20Diagram%20-%20microservices,%20Caffeine%20in-memory%20cache.jpg)

The current deployable system is a Spring Boot modular Core and a separate Payment Service behind a
Spring Cloud API Gateway, with a React SPA, PostgreSQL, Redis, RS256 authentication,
bounded in-memory Gateway rate-limit state, and manifests for a single-node k3s deployment. The
diagram is the target architecture; the Trip Search → Caffeine → Debezium/Kafka and distributed
reservation-timeout vertical slices are executable in Compose and k3s. The Payment vertical slice
is also connected end to end through the Gateway, mock provider, CDC settlement, and refund outbox.

Already implemented:

- **Replica-safe account revocation:** Every backend process reconstructs a local Caffeine
  account-state projection from PostgreSQL plus the retained Debezium stream. Healthy JWT requests
  avoid a DB query; startup, stale heartbeat, malformed events, or cache eviction switch back to
  PostgreSQL.
- **Bounded edge state:** The single-replica Gateway stores only rate-limit windows in a bounded
  Caffeine cache; it does not keep authorization state at the edge.
- **Local Trip Search cache with broadcast invalidation:** Every backend pod owns a bounded
  Caffeine cache. Debezium publishes changes from search-related PostgreSQL tables to one Kafka
  topic, and a unique consumer group per pod makes every replica invalidate its local copy.
- **Distributed reservation timeout:** Creating a reservation persists it and schedules an
  absolute ten-minute deadline in Redis after the PostgreSQL transaction commits. Redis Pub/Sub
  wakes every backend pod, while one atomic Lua lease plus a PostgreSQL row lock makes the
  effective `PENDING` → `TIMED_OUT` transition single-owner and idempotent. Startup and periodic
  reconciliation restore missing deadlines from PostgreSQL after Redis loss or a
  scheduler-disabled deployment.
- **Reservation closure payment reconciliation:** Debezium routes reservation lifecycle changes
  to a dedicated Kafka topic. One Payment Service replica reconciles a `TIMED_OUT` or `CANCELLED`
  reservation with its local payment and provider session. A separate delayed retry topic covers
  payment/session creation racing the closure without blocking later reservation events. An
  unfinished attached session is cancelled or marked failed; a provider success is persisted as
  `COMPLETED` and enters the existing payment CDC and refund-outbox lane, so closure handling does
  not introduce a second refund owner.
- **Lightweight Kubernetes orchestration:** Hardened k3s manifests cover the API Gateway,
  backend, PostgreSQL, ingress, health probes, Secrets, and non-root security contexts.
- **Routed two-phase Payment Service:** The isolated Payment Service remains an internal ClusterIP,
  but the Gateway routes authenticated `/api/payments/**` requests to it before the broad Core
  route. It uses its own Flyway-managed schema and a deterministic mock provider. Confirmation
  records a terminal result from an existing provider session before consulting the current
  reservation state, so a late successful charge still enters the CDC compensation flow.
- **Asynchronous payment completion:** Debezium routes completed Payment Service rows to a
  dedicated Kafka topic. One shared backend consumer group validates the fat event under a
  reservation row lock and atomically persists an immutable receipt keyed by the Payment Service
  payment ID. Exact Kafka replays return the stored outcome, while separate late, duplicate-charge,
  or mismatched payments remain fail-closed with a durable refund-required result.
- **Transactional reverse refund lane:** A new refund-required settlement decision writes its
  immutable receipt and refund command in one Core transaction. Cancelling a reservation with a
  confirmed Payment Service receipt writes the same durable command before the cancellation can
  commit. Debezium routes the outbox row to a compacted Kafka topic, and one Payment Service replica
  executes the provider refund with payment-ID idempotency. Late completion after cancellation,
  expiration, or account revocation follows the same path. The legacy synchronous Core payment
  endpoint has been removed after the staged client cutover. Bulk trip-cancellation serialization
  and poison-command operator tooling remain explicit teaching-project limitations.
- **Backend autoscaling demonstration:** A CPU-based Kubernetes HPA scales the modular backend
  from one to three replicas. A self-checking Trip Search workload sustains cache-miss traffic long
  enough to trigger scaling, then verifies that the single Gateway rejects requests above its
  5,000-request client quota.
- **Asymmetric authentication:** RS256 signing and verification use externally
  mounted PEM files.
- **API Gateway edge:** Traefik routes public API traffic through trace propagation,
  CORS handling, per-client rate limiting, and public-key JWT validation before the internal
  backend.
- **Correlated application logs:** Gateway and backend emit one structured access event per API
  response and share the Gateway-generated `X-Trace-Id`. Container deployments use Spring Boot's
  built-in ECS JSON format without an additional logging dependency.

Roadmap:

- **Indirect connections:** Multi-trip bookings with transfers in a single ticket, utilizing a graph algorithm for optimal path selection.
- **Driver interface and state machine:** A dedicated driver interface backed by a finite state machine (FSM) to manage the trip execution flow.
- **Admin interface:** An administrative dashboard with sophisticated business logic for managing routes, schedules, buses, and driver allocations.
- **Microservice decomposition:** Complete the notification-service extraction and replace the
  deterministic Payment Service provider adapter with a real sandbox integration. The existing
  payment boundary, isolated schema, Kafka CDC settlement, and refund outbox remain the reference
  pattern.
- **Modular backend core decomposition (DDD):** Decomposing the core backend into distinct modules aligned with Domain-Driven Design (DDD) principles (Booking, Trip Execution, Trip Search, Fleet, Geography & Routing, and Auth & Identity) within a single application codebase while preserving the internal layered structure of each module.
- **Authorization hardening:** Move the teaching blacklist projection to a durable compacted state model if account identifiers ever become reusable or JWT lifetime exceeds CDC retention.
- **Event-driven communication:** Utilizing Kafka fat events to minimize callback queries back to the core service.

---

## Log Aggregation (Elasticsearch)

The Java services log Elastic Common Schema JSON to stdout
(`CONSOLE_LOG_STRUCTURED_FORMAT=ecs`), so aggregation is a matter of collecting and indexing
rather than parsing. An opt-in Compose profile adds Elasticsearch, Kibana, and a Filebeat
collector that reads the container logs and decodes the ECS payload back into fields:

```bash
COMPOSE_PROFILES=dev,observability docker compose up --build -d
```

Kibana is then at http://localhost:5601. The data view and a dashboard are imported on startup by
the `kibana-init` job, so nothing has to be created by hand — open **Omnibus — request overview**
for response classes over time, failures by service, and the busiest controller methods.

Because the application fields survive collection, Gateway and Core events can be correlated by
the Gateway-generated `trace.id`. Payment Service also emits structured logs, but end-to-end trace
propagation through Payment Service and its internal Core call is not yet implemented. Traffic can
also be sliced by `event.action`, `http.response.status_code`, or `code.function`.

The dashboard lives in [deploy/kibana/omnibus-dashboard.ndjson](deploy/kibana/omnibus-dashboard.ndjson).
Edit it in Kibana, export the saved objects over that file, and the next start redeploys it — the
import runs with `overwrite=true`.

The profile is opt-in because Elasticsearch costs roughly a gigabyte of RAM that the application
stack itself does not need. Its port stays on loopback, and security is disabled on the node on
that basis; it holds only logs and is never published.

## Design Patterns

Each entry states where the pattern lives and what problem it solves here — the patterns were
adopted to answer concrete constraints, not applied decoratively.

### Transactional Outbox

`PaymentRefundCommand` ([model](src/main/java/cz/cvut/ear/bus2holiday/model/PaymentRefundCommand.java),
[consumer](payment-service/src/main/java/cz/cvut/ear/bus2holiday/payment/refund/PaymentRefundCommandConsumer.java))

A refund has to happen exactly once even though it spans two services. Publishing to Kafka from
inside the Core transaction would allow a message for a transaction that later rolls back, and
publishing after commit would lose the message if the process dies in between. Core instead writes
the refund command to its own table in the same transaction as the business change; Debezium reads
the committed row from the WAL and publishes it. The database commit is the single point of truth,
so the message cannot disagree with the data.

### Strategy

[`PaymentGateway`](payment-service/src/main/java/cz/cvut/ear/bus2holiday/payment/gateway/PaymentGateway.java)
with [`MockPaymentGateway`](payment-service/src/main/java/cz/cvut/ear/bus2holiday/payment/gateway/mock/MockPaymentGateway.java);
selected by `PAYMENT_GATEWAY_PROVIDER`.

The provider is an external dependency that must be swappable without touching payment logic, and
must be substitutable in tests and demos. `PaymentApplicationService` depends on the interface only.

The reservation timeout scheduler uses the same shape:
[`ReservationTimeoutTaskScheduler`](src/main/java/cz/cvut/ear/bus2holiday/reservation/timeout/ReservationTimeoutTaskScheduler.java)
has a Redis implementation and a disabled no-op implementation, so deployments without Redis
degrade instead of failing to start.

### Observer

[`CdcBatchObserver`](src/main/java/cz/cvut/ear/bus2holiday/messaging/CdcBatchObserver.java),
implemented by [`RevocationCdcObserver`](src/main/java/cz/cvut/ear/bus2holiday/security/revocation/RevocationCdcObserver.java)

Several subsystems must react to the same stream of database changes. The consumer publishes
batches to registered observers rather than knowing what depends on them, so a new reaction is a
new bean and not an edit to the consumer.

### Facade (Application Service)

[`PaymentApplicationService`](payment-service/src/main/java/cz/cvut/ear/bus2holiday/payment/application/PaymentApplicationService.java)

Initiating a payment means checking booking eligibility over HTTP against Core, persisting a
transaction, and calling the gateway. The controller sees one method instead of three
collaborators, which keeps the orchestration order — and its failure handling — in one place.

### State

[`ReservationStatus`](src/main/java/cz/cvut/ear/bus2holiday/model/enums/ReservationStatus.java),
[`PaymentStatus`](src/main/java/cz/cvut/ear/bus2holiday/model/enums/PaymentStatus.java),
[`TripStatus`](src/main/java/cz/cvut/ear/bus2holiday/model/enums/TripStatus.java),
[`GatewayPaymentState`](payment-service/src/main/java/cz/cvut/ear/bus2holiday/payment/gateway/GatewayPaymentState.java)

Reservations, payments, and trips each move through a lifecycle where only certain transitions are
legal, and transitions arrive concurrently from users, schedulers, and CDC events. The permitted
transitions are drawn in `spec/parsed_diagrams/State_machine_*.txt` and enforced in the services
that own each aggregate.

### Repository

[`dao/`](src/main/java/cz/cvut/ear/bus2holiday/dao) — Spring Data JPA interfaces.

Persistence is expressed as collection-like interfaces, which keeps query construction out of the
service layer and lets integration tests run the real queries against PostgreSQL via Testcontainers.

### Data Mapper (DTO)

[`dto/mapper/`](src/main/java/cz/cvut/ear/bus2holiday/dto/mapper) — seven mappers.

JPA entities carry lazy associations and internal fields that must not reach the API. Mappers keep
the wire contract independent of the persistence model, so a schema change does not silently alter
a response.

### Chain of Responsibility

`BackendAccessLogFilter` → `JwtAuthenticationFilter` → `InternalSystemAuthenticationFilter`
([observability](src/main/java/cz/cvut/ear/bus2holiday/observability),
[config](src/main/java/cz/cvut/ear/bus2holiday/config),
[security](src/main/java/cz/cvut/ear/bus2holiday/security))

Cross-cutting concerns are ordered links in a chain, each free to handle a request or pass it on.
Ordering is explicit, so authentication cannot run before a trace ID exists.

### Publish–Subscribe

Kafka topics `omnibus.cache-invalidation`, `omnibus.payments`, `omnibus.reservations`.

Cache invalidation must reach *every* replica, while payment events must be processed by exactly
one. Both are the same transport with different consumer-group strategies: a per-pod group ID
broadcasts, a stable shared group ID distributes.

### Interceptor

[`ControllerAuditInterceptor`](src/main/java/cz/cvut/ear/bus2holiday/observability/ControllerAuditInterceptor.java),
registered in [`WebMvcConfig`](src/main/java/cz/cvut/ear/bus2holiday/config/WebMvcConfig.java)

A servlet filter runs before Spring MVC resolves a handler and can only report the raw URL. The
interceptor runs after resolution, so it attributes a request to `UserController#getMe` rather than
to a URL containing identifiers — which is what makes latency and error rates groupable per
endpoint.

## Operations

Environment variables, key generation, Compose, GitLab CI/CD, k3s health checks,
backup, rollback, and key rotation are documented in
[docs/OPERATIONS.md](docs/OPERATIONS.md).

The demonstration host on Oracle Cloud — instance shape, the two firewall layers that traffic has
to pass, the deployment-specific configuration, and the update procedure — is documented
separately in [docs/DEPLOYMENT-ORACLE.md](docs/DEPLOYMENT-ORACLE.md).

## Versioning and Releases

The repository is versioned as a whole under [Semantic Versioning](https://semver.org/): the three
Maven modules and the frontend package share one number, so a tag identifies a state of the entire
system. Every release is an annotated `vMAJOR.MINOR.PATCH` tag cut from `main`, and the CI
`release` job publishes it to the project's Releases page.

Release history and the versioning policy are in [CHANGELOG.md](CHANGELOG.md).

---

## Screenshots

Below are screenshots showcasing the interface and workflows of the Omnibus client application.

![Homepage and Search Panel](frontend/src/assets/screenshots/image_2026-06-20_03-29-51.png)

![User Registration and Geolocation](frontend/src/assets/screenshots/image_2026-06-14_23-47-19.png)

![User Profile Settings](frontend/src/assets/screenshots/image_2026-06-14_23-47-43.png)

![Trip Search Results](frontend/src/assets/screenshots/image_2026-06-14_23-48-02.png)

![Interactive SVG Seat Selection Map](frontend/src/assets/screenshots/image_2026-06-14_23-48-34.png)

![Booking Summary and Checkout](frontend/src/assets/screenshots/image_2026-06-14_23-48-50.png)

![Reservations List and Boarding Pass](frontend/src/assets/screenshots/image_2026-06-14_23-50-21.png)

---

## Authors

**Ivan Shestachenko, Mykhailo Plokhin, 2026, B6B36EAR, B6B36NSS, B0B39KAJ @ FEE CTU**
