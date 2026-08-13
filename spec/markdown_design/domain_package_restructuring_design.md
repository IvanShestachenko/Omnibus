# Domain Package Restructuring Design

## 1. Motivation

Current project structure follows **entity-based layering** — all controllers live in `controller/`, all services in `service/`, all DAOs in `dao/`, etc. This creates a flat architecture where domain boundaries are invisible: `TripController` handles endpoints for Trip Search, Trip Execution, and Booking concerns simultaneously.

The goal is to transition to a **domain-module-based structure** aligned with our component diagram's Bounded Contexts, while preserving layered architecture **within** each module.

---

## 2. Architectural Decisions

### 2.1. Controllers: Entity-Based → Domain-Based

Current entity-based controllers (e.g. `ReservationController`, `TripController`) will be replaced by **domain controllers** scoped to a specific Bounded Context (e.g. `BookingController`, `TripExecutionController`, `TripSearchController`).

**Rationale:**
- A single entity (`Trip`) participates in multiple Bounded Contexts. Entity-based controllers force unrelated endpoints into one class.
- Domain controllers group endpoints by **business capability**, not by database table.
- Enables future microservice extraction: an entire domain controller can be moved out without modification.

### 2.2. Services: Entity-Based → Domain-Based

Current entity-based services (e.g. `TripService` containing search, execution, and booking logic) will be split into domain-scoped services (e.g. `BookingService`, `TripExecutionService`, `TripSearchService`).

### 2.3. Shared Kernel: JPA Entities & Repositories

JPA entity classes (`@Entity`) and Spring Data repository interfaces (`extends JpaRepository`) remain in a **shared kernel** outside domain module packages.

**Rationale (Entities):**
- All modules share the same PostgreSQL schema (`Core backend schema`).
- Duplicating `@Entity` classes across modules would create conflicting Hibernate mappings for the same tables.
- The Shared Kernel pattern (DDD) explicitly addresses this — entities shared across Bounded Contexts live in a common package.

**Rationale (Repositories):**
- Spring Data JPA repositories are **interfaces**, not classes — there is no implementation code to duplicate.
- While a shared repository technically exposes all query methods to all modules (violating Principle of Least Privilege), this is an acceptable trade-off because:
  - The DAO layer is an **infrastructure layer** for data access; business constraints are enforced in the service layer.
  - Repository inheritance (domain-specific child interfaces) was considered but rejected: it creates ambiguous decisions when 2 out of 3 modules need the same query method (put in parent → third module gets unwanted access; duplicate → violates DRY).
  - Code review is sufficient to catch misuse at this scale.

### 2.4. DTOs, Mappers, Domain Exceptions: Inside Domain Modules

Each module defines its own:
- **Request/Response DTOs** — reflecting the module's specific API contract.
- **Mappers** — transforming shared JPA entities into domain-specific DTOs.
- **Domain exceptions** — e.g. `CancellationNotAllowedException` belongs to `module/booking/exception/`.

### 2.5. Cross-Cutting Infrastructure: Outside Domain Modules

Packages that serve all modules universally remain outside domain packages:
- `config/` — Spring Security configuration, CORS, JWT filter, application config.
- `security/` — `JwtTokenProvider`, `SecurityUtils`, `UserDetailsServiceImpl`.
- `exception/` — `GlobalExceptionHandler`, `ApiError`, universal exceptions (`ResourceNotFoundException`, `ForbiddenException`, `UnauthorizedException`).
- `utils/` — shared constants and utilities.

---

## 3. Target Package Structure

```
cz.cvut.ear.bus2holiday/
├── Bus2holidayApplication.java
│
├── config/                                  ← Cross-cutting infrastructure
│   ├── AppConfig.java
│   ├── CorsConfig.java
│   ├── SecurityConfig.java
│   └── JwtAuthenticationFilter.java
│
├── security/                                ← Cross-cutting infrastructure
│   ├── JwtTokenProvider.java
│   ├── SecurityUtils.java
│   ├── UserDetailsServiceImpl.java
│   ├── AuthenticationSuccess.java
│   ├── AuthenticationFailure.java
│   └── model/
│       └── UserDetails.java
│
├── model/                                   ← Shared Kernel (JPA entities)
│   ├── BaseEntity.java
│   ├── User.java
│   ├── Trip.java
│   ├── Reservation.java
│   ├── ReservationPassenger.java
│   ├── Route.java
│   ├── RouteStop.java
│   ├── Terminal.java
│   ├── Bus.java
│   ├── Driver.java
│   └── enums/
│       ├── TripStatus.java
│       ├── ReservationStatus.java
│       ├── CancelReason.java
│       └── ...
│
├── dao/                                     ← Shared Kernel (Repositories)
│   ├── TripRepository.java
│   ├── ReservationRepository.java
│   ├── ReservationPassengerRepository.java
│   ├── RouteRepository.java
│   ├── RouteStopRepository.java
│   ├── TerminalRepository.java
│   ├── BusRepository.java
│   ├── DriverRepository.java
│   ├── UserRepository.java
│   └── PaymentRepository.java
│
├── exception/                               ← Shared exceptions & handler
│   ├── GlobalExceptionHandler.java
│   ├── ApiError.java
│   ├── ResourceNotFoundException.java
│   ├── ForbiddenException.java
│   └── UnauthorizedException.java
│
├── utils/                                   ← Shared utilities
│   └── Constants.java
│
└── module/
    │
    ├── booking/                             ← Booking Module (Bounded Context)
    │   ├── controller/
    │   │   └── BookingController.java
    │   ├── service/
    │   │   └── BookingService.java
    │   ├── dto/
    │   │   ├── request/
    │   │   │   └── CreateReservationRequest.java
    │   │   ├── response/
    │   │   │   └── ReservationResponse.java
    │   │   └── mapper/
    │   │       └── ReservationMapper.java
    │   └── exception/
    │       ├── CancellationNotAllowedException.java
    │       ├── SeatUnavailableException.java
    │       └── ReservationNotFoundException.java
    │
    ├── tripexecution/                       ← Trip Execution Module (Bounded Context)
    │   ├── controller/
    │   │   └── TripExecutionController.java
    │   ├── service/
    │   │   └── TripExecutionService.java
    │   ├── dto/
    │   │   ├── response/
    │   │   │   └── TripResponse.java
    │   │   └── mapper/
    │   │       └── TripMapper.java
    │   └── exception/
    │       └── ...
    │
    ├── tripsearch/                          ← Trip Search Module (Bounded Context)
    │   ├── controller/
    │   │   └── TripSearchController.java
    │   ├── service/
    │   │   └── TripSearchService.java
    │   ├── dto/
    │   │   ├── response/
    │   │   │   └── TripSearchResultResponse.java
    │   │   └── mapper/
    │   │       └── TripSearchMapper.java
    │   └── exception/
    │       └── ...
    │
    ├── fleet/                               ← Fleet Management Module (Bounded Context)
    │   ├── controller/
    │   │   └── FleetController.java
    │   ├── service/
    │   │   └── FleetService.java
    │   ├── dto/
    │   │   ├── request/
    │   │   ├── response/
    │   │   │   ├── BusResponse.java
    │   │   │   └── DriverResponse.java
    │   │   └── mapper/
    │   │       ├── BusMapper.java
    │   │       └── DriverMapper.java
    │   └── exception/
    │       └── ...
    │
    ├── geography/                           ← Geography & Routing Module (Bounded Context)
    │   ├── controller/
    │   │   └── GeographyController.java
    │   ├── service/
    │   │   └── GeographyService.java
    │   ├── dto/
    │   │   ├── response/
    │   │   │   ├── RouteResponse.java
    │   │   │   └── TerminalResponse.java
    │   │   └── mapper/
    │   │       ├── RouteMapper.java
    │   │       └── TerminalMapper.java
    │   └── exception/
    │       └── ...
    │
    └── auth/                                ← Auth & Identity Module (Bounded Context)
        ├── controller/
        │   └── AuthController.java
        ├── service/
        │   └── AuthService.java
        ├── dto/
        │   ├── request/
        │   ├── response/
        │   │   └── UserResponse.java
        │   └── mapper/
        │       └── UserMapper.java
        └── exception/
            └── ...
```
