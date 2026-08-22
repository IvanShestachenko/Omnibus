# Asymmetric JWT Authentication & Session Lifecycle Design

This document specifies the architecture for user authentication, token signing using asymmetric keys (RS256), session renewal options, and token revocation strategies within the Omnibus system.

---

## 1. Asymmetric Key Configuration (RS256)

To ensure modular decoupling and prevent peripheral services from making database calls to the core user schema or REST calls to the Auth module, the system uses asymmetric **RSA-2048 signing (RS256)**:

* **Private Key (RSA-2048, PEM/PKCS8):** Configured in the `application.yml` of the Core Monolith under the specific profile of the `Auth & Identity Module`. It is kept strictly secret and used solely for signing generated tokens during login.
* **Public Key (RSA-2048, PEM/X509):** Configured in the general `application.yml` of the Core Monolith (accessible to all core modules like Booking, Trip Execution) and also duplicated in the `application.yml` of the Payment microservice. It is used to verify token signatures in-memory without hitting the database.

---

## 2. The Revocation Problem in Stateless Architectures

Because the system uses asymmetric stateless verification, target modules validate the user's role and identity purely in-memory by verifying the JWT's signature. The backend does not query the database for user information on every incoming request.

This design introduces a security gap: if an administrator bans a user account, any active JWT token previously issued to that user remains cryptographically valid until its expiration time. Since the token lifespan (session duration) is set to **12 hours** (and cannot be decreased due to business requirements), a banned user could theoretically access protected resources for up to 12 hours.

---

## 3. Instant Token Revocation via Caffeine Blacklist & CDC

To bridge the gap between stateless performance and instant security, the system maintains a local blacklist of banned user IDs on each running backend instance.

### Database Schema Updates
The `users` table is updated with two columns:
* `is_banned` (boolean): Flags whether the user is banned.
* `banned_at` (timestamp): Stores the date and time when the ban was enacted (always `NULL` when `is_banned = false`).

### Blacklist Lifecycle & Eviction Logic
Each backend instance maintains a local **Caffeine Cache (`bannedUsers`)** containing only the IDs of users banned within the last 48 hours. Any token issued *prior* to a ban will expire within 12 hours, meaning a 48-hour window provides a safe buffer (accounting for server clock drift). 

This cache is managed via two complementary mechanisms:
1. **Built-in Caffeine Eviction (Exclusive to `bannedUsers`):** The `.expireAfterWrite(48, TimeUnit.HOURS)` policy is configured **strictly and only** for the `bannedUsers` cache map. The other three caches (`terminals`, `routeStops`, and `trips`) do not use this key-level expiration configuration.
2. **Scheduled Full Reload (Applies to all 4 Caches):** A single `@Scheduled` task runs every **12 hours** to reload and replace all 4 Caffeine cache maps (`terminals`, `routeStops`, `trips`, and `bannedUsers`) to refresh the application data. For the `bannedUsers` cache, this task executes an independent query (`SELECT id FROM users WHERE is_banned = true AND banned_at >= NOW() - INTERVAL '2 days'`) and atomically swaps/inserts the fresh data. This background loading eliminates the risk of *cache stampede* and ensures that no banned ID is temporarily missing during the reload procedure.


### Real-Time Invalidation Propagation
When a ban or unban occurs, the event is distributed instantly across all running instances via the existing database WAL CDC pipeline:
* **Debezium** captures the database update in the `users` table and publishes a CDC record to the Kafka `cache-invalidation-topic`.
* The `Caffeine Cache & Invalidation Module` on each of the 5 running instances consumes the event and immediately adds (or invalidates) the `userId` in its local `bannedUsers` cache.

---

## 4. Role Hierarchy & Access Control (RBAC)

To align with the domain model and prevent security/privilege leakage, roles are completely segregated. Employees (Drivers, Admins, SuperAdmins) do not inherit customer (Passenger) privileges, and customers cannot access corporate interfaces.

### Role Categorization
1. **Anonymous / Guest:** Unauthenticated visitors.
   * *Privileges:* `Register`, `Log in`, `Search trips`.
2. **Logged-in User:** The base authenticated user (`isAuthenticated()`).
   * *Privileges:* `View own profile` (`GET /api/auth/me`).
3. **Passenger (Customer):** Regular passenger account (`ROLE_PASSENGER`).
   * *Privileges:* Inherits `Logged-in User`. Plus: `Update own profile` (`PUT /api/auth/me`), `Book trip`, `Pay reservation`, `Cancel reservation`, `View own reservations`, `View reservation details`, `Show reservation QR`, `Search trips`.
4. **Driver (Employee):** Bus drivers.
   * *Privileges:* Inherits `Logged-in User`. Plus: `View assigned trips`, `Check-in passengers`, `Indicate trip start / completion`, `Indicate trip delay`, `Indicate arrival / departure from route stop`, `Start / finish boarding`.
5. **Admin (Employee):** System dispatchers and managers.
   * *Privileges:* Inherits `Logged-in User`. Plus: `Manage trips`, `Manage fleet`, `Manage drivers`, `Provide user support`, `Ban User account` (restricted to Passenger accounts).
6. **SuperAdmin (Employee):** High-level administrators.
   * *Privileges:* Inherits `Admin`. Plus: `Manage routes`, `Manage terminals`, `Ban Driver / Admin account` (banning other employees).

### Banning & Authorization Business Logic
* **Standard Admin Limits:** A standard `Admin` can ban `Passenger` accounts. At runtime, the ban service fetches the target user and validates that it is an instance of `Passenger`. If it is an instance of `Driver` or `Admin`, the request is rejected with `403 Forbidden`.
* **SuperAdmin Privileges:** Only a `SuperAdmin` can ban standard `Admin` or `Driver` accounts, preventing regular dispatchers from locking out staff.

---

## 5. Unified Class Inheritance (JPA Joined Table + Polymorphic Getter)

To optimize database scalability and avoid database-level `ENUM` constraints (which block database tables during migrations/schema updates and are detrimental to the scaling of distributed systems), the `role` enum column is completely removed from the `User` entity and the database `users` table.

Instead, the system utilizes a **Pure Joined Table Inheritance** model where all user roles (Passengers, Drivers, Admins, SuperAdmins) are modeled as distinct Java classes inheriting from a shared base `User` entity. Since roles are immutable and assigned strictly at creation time, they are modeled entirely through class-level inheritance.

### Database Structure

Using JPA's `@Inheritance(strategy = InheritanceType.JOINED)`, the relational database maps each subclass to its own distinct table containing only role-specific attributes:

```sql
-- Base table: core credentials and status
CREATE TABLE IF NOT EXISTS users (
    id BIGSERIAL PRIMARY KEY,
    email VARCHAR(255) NOT NULL UNIQUE,
    password_hash VARCHAR(255) NOT NULL,
    is_banned BOOLEAN NOT NULL DEFAULT FALSE,
    banned_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- Passenger subclass table
CREATE TABLE IF NOT EXISTS passenger (
    user_id BIGINT PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    loyalty_points INTEGER NOT NULL DEFAULT 0
);

-- Driver subclass table
CREATE TABLE IF NOT EXISTS driver (
    user_id BIGINT PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    license_number VARCHAR(50) NOT NULL UNIQUE,
    license_expiry DATE NOT NULL,
    is_available BOOLEAN NOT NULL DEFAULT TRUE
);

-- Admin subclass table
CREATE TABLE IF NOT EXISTS admin (
    user_id BIGINT PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE
);

-- SuperAdmin subclass table (extends Admin)
CREATE TABLE IF NOT EXISTS super_admin (
    user_id BIGINT PRIMARY KEY REFERENCES admin(user_id) ON DELETE CASCADE
);
```

### Java Class Representation

The Java code maps the class hierarchy cleanly using JPA annotations. Type-safety is enforced at compile time, and role retrieval is resolved polymorphically.

```java
// Base abstract User entity mapped to 'users' table
@Entity
@Table(name = "users")
@Inheritance(strategy = InheritanceType.JOINED)
public abstract class User extends BaseEntity {
    @Column(nullable = false, unique = true, length = 255)
    private String email;

    @Column(name = "password_hash", nullable = false, length = 255)
    private String passwordHash;

    @Column(name = "is_banned", nullable = false)
    private boolean isBanned = false;

    @Column(name = "banned_at")
    private OffsetDateTime bannedAt;

    // Polymorphic method to determine role dynamically
    public abstract String getRoleName();
}

// Passenger role
@Entity
@Table(name = "passenger")
public class Passenger extends User {
    @Column(name = "loyalty_points", nullable = false)
    private Integer loyaltyPoints = 0;

    @Override
    public String getRoleName() {
        return "PASSENGER";
    }
    
    // Getters and setters...
}

// Driver role
@Entity
@Table(name = "driver")
public class Driver extends User {
    @Column(name = "license_number", nullable = false, unique = true)
    private String licenseNumber;

    @Column(name = "license_expiry", nullable = false)
    private LocalDate licenseExpiry;

    @Column(name = "is_available", nullable = false)
    private boolean isAvailable = true;

    @Override
    public String getRoleName() {
        return "DRIVER";
    }
    
    // Getters and setters...
}

// Admin role
@Entity
@Table(name = "admin")
public class Admin extends User {
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "office_id")
    private Office office;

    public Office getOffice() {
        return office;
    }

    public void setOffice(Office office) {
        this.office = office;
    }

    @Override
    public String getRoleName() {
        return "ADMIN";
    }
}

// SuperAdmin role extending Admin
@Entity
@Table(name = "super_admin")
public class SuperAdmin extends Admin {
    @Override
    public String getRoleName() {
        return "SUPER_ADMIN";
    }
}
```

### JWT Generation & Spring Security Integration

1. **Token Generation:**
   During authentication, the Auth service loads the `User` object (which is polymorphically resolved to `Passenger`, `Driver`, `Admin`, or `SuperAdmin`). It embeds the role directly into the JWT claims:
   ```java
   String token = JWT.create()
       .withSubject(user.getId().toString())
       .withClaim("role", user.getRoleName())
       .withExpiresAt(new Date(System.currentTimeMillis() + EXPIRATION_TIME))
       .sign(Algorithm.RSA256(publicKey, privateKey));
   ```

2. **Role-Based Post-Login Navigation (React SPA):**
   Upon successful authentication (`POST /api/auth/login` returning `200 OK`), the frontend stores the JWT token and user metadata in `LocalStorage`, updates `AuthContext`, and performs role-specific redirection:
   - **`PASSENGER` / `USER`:** Redirects to the original requested page or main search page.
   - **`ADMIN` / `SUPER_ADMIN`:** Redirects to the Admin Panel management dashboard.
   - **`DRIVER`:** Redirects to the driver's trip execution schedule: `/fleet/trips?driverId=<userId>`.

3. **Stateless Authorization (Resource Servers):**
   Peripheral microservices and monolith modules verify the JWT in-memory using the public RSA key. They extract the `"role"` claim and populate the Spring Security context with `SimpleGrantedAuthority`:
   ```java
   String role = jwt.getClaim("role").asString();
   List<GrantedAuthority> authorities = List.of(new SimpleGrantedAuthority("ROLE_" + role));
   UsernamePasswordAuthenticationToken auth = 
       new UsernamePasswordAuthenticationToken(userId, null, authorities);
   SecurityContextHolder.getContext().setAuthentication(auth);
   ```

4. **Controller Security Configuration:**
   Method-level security is enforced using Spring's `@PreAuthorize` annotation, separating passenger and corporate workflows:
   ```java
   // Passenger-only endpoint
   @PostMapping("/reservations")
   @PreAuthorize("hasRole('PASSENGER')")
   public ResponseEntity<ReservationResponse> bookTrip(...) { ... }

   // Admin-only endpoint
   @PostMapping("/trips")
   @PreAuthorize("hasRole('ADMIN')")
   public ResponseEntity<TripResponse> createTrip(...) { ... }

   // SuperAdmin-only endpoint
   @PostMapping("/terminals")
   @PreAuthorize("hasRole('SUPER_ADMIN')")
   public ResponseEntity<TerminalResponse> createTerminal(...) { ... }
   ```

---

## 6. User Ban / Unban & Real-Time Security Enforcement

### 6.1 Polymorphic Role Resolution & Ban Validation
- **Polymorphic JPA Retrieval:** Executing `userRepository.findById(targetUserId)` issues 1 single SQL `SELECT` with `LEFT JOIN`s across `passenger`, `driver`, `admin`, and `super_admin` tables (`InheritanceType.JOINED`). JPA automatically instantiates the concrete subclass (`Passenger`, `Driver`, `Admin`, `SuperAdmin`) and polymorphically resolves `user.getRole()`.
- **Self-Ban Guard:** Admins cannot ban their own account (`currentAdminId != targetUserId`).
- **SuperAdmin Protection Guard:** `SUPER_ADMIN` accounts are immune to banning (`user.getRole() != Role.ROLE_SUPER_ADMIN`).
- **Driver Active Shifts Guard:** If `operation == 'ban'` and `targetUser.getRole() == 'ROLE_DRIVER'`, the service checks for active or scheduled trips (`driverHasActiveTrips(targetUser.id, statuses: ['SCHEDULED', 'IN_PROGRESS'])`). If true, throws `InvalidUserOperationException` mapped to **`409 Conflict`** (`"Cannot ban driver with assigned active or scheduled trips. Reassign trips first"`).

### 6.2 Real-Time Ban Propagation (Zero Latency)
1. **Endpoint Access:** `PUT /api/auth/users/{id}/ban-status` (Body: `{"isBanned": boolean}`, protected by `hasAnyRole('ROLE_ADMIN', 'ROLE_SUPER_ADMIN')`).
2. **DB Update:** `UPDATE users SET is_banned = :isBanned, banned_at = (CASE WHEN :isBanned THEN NOW() ELSE NULL END) WHERE id = :userId`.
3. **Debezium WAL CDC:** Captures the `UPDATE users` event and publishes to `Kafka cache invalidation topic`.
4. **Caffeine Cache Update:** `bannedUsers` Caffeine map updates immediately (`bannedUsers.put(userId, true)`).
5. **Spring Security Filter Chain Enforcement:** On every subsequent HTTP request, Spring Security filter checks `bannedUsers.get(userId)`. If `true`, throws `LockedException` $\rightarrow$ returns `403 Forbidden` and invalidates active session!