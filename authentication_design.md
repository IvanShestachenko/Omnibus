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

## 4. Administrative Role Hierarchy: Super-Admin

High-risk administrative operations—specifically banning standard administrators and performing CRUD operations on highly sensitive core entities (Terminals, Routes, RouteStops)—are strictly restricted to the **`SUPER_ADMIN`** role.

* The `SUPER_ADMIN` role logically inherits from the `ADMIN` role, possessing all dispatcher privileges plus elevated system access.
* While the `SuperAdmin` entity does not introduce any unique database attributes currently, it is modeled as a distinct extension entity linked by ID (following the same composition pattern as `Driver` and `Admin`). This structure ensures the system is prepared for future role-specific attributes (such as specialized access logs or region management permissions).

---


## 5. Unified Class Inheritance (JPA Joined Table + Polymorphic Getter)

To optimize database scalability and avoid database-level `ENUM` constraints (which block database tables during migrations/schema updates and are detrimental to the scaling of distributed systems), the `role` enum column is completely removed from the `User` entity and the database `users` table.

Instead, the system utilizes a **Pure Joined Table Inheritance** model where all user roles (Passengers, Drivers, Admins, SuperAdmins) are modeled as distinct Java classes inheriting from a shared base `User` entity. Since employees (drivers, admins) and customers (passengers) are strictly segregated business entities created through their own specialized procedures (they cannot be dynamically promoted or demoted in-system), they do not use composition and are modeled entirely through class-level inheritance.

### Database Structure

Using JPA's `@Inheritance(strategy = InheritanceType.JOINED)`, the relational database maps each subclass to its own distinct table containing only role-specific attributes:

1. **`users` (Base table):** Acts as the credentials and core user profile repository.
   * *Fields:* `id` (PK), `email`, `password`, `is_banned`, `banned_at`, `created_at`, `updated_at`.
2. **`passenger` (Passenger subclass table):**
   * *Fields:* `user_id` (PK, FK ➔ `users.id`), `loyalty_points`.
3. **`driver` (Driver subclass table):**
   * *Fields:* `user_id` (PK, FK ➔ `users.id`), `license_number`, `license_expiry`, `is_available`.
4. **`admin` (Admin subclass table):**
   * *Fields:* `user_id` (PK, FK ➔ `users.id`).
5. **`super_admin` (SuperAdmin subclass table):**
   * *Fields:* `user_id` (PK, FK ➔ `admin.user_id`).

This structure keeps the database strictly normalized. The role of any user is determined solely by the existence of a corresponding row in a subclass table (e.g. if a record exists in `super_admin`, the user is a `SUPER_ADMIN`).

### Java Class Representation

```java
// Base abstract User entity mapped to 'users' table
@Entity
@Table(name = "users")
@Inheritance(strategy = InheritanceType.JOINED)
public abstract class User {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    
    private String email;
    private String password;
    private boolean isBanned;
    private OffsetDateTime bannedAt;

    // Polymorphic method to determine role dynamically
    public abstract String getRoleName();
}

// Passenger role mapped to 'passenger' table
@Entity
@Table(name = "passenger")
public class Passenger extends User {
    private Integer loyaltyPoints;

    @Override
    public String getRoleName() {
        return "PASSENGER";
    }
}

// Driver role mapped to 'driver' table
@Entity
@Table(name = "driver")
public class Driver extends User {
    private String licenseNumber;
    private LocalDate licenseExpiry;
    private boolean isAvailable;

    @Override
    public String getRoleName() {
        return "DRIVER";
    }
}

// Admin role mapped to 'admin' table
@Entity
@Table(name = "admin")
public class Admin extends User {
    @Override
    public String getRoleName() {
        return "ADMIN";
    }
}

// SuperAdmin role mapped to 'super_admin' table extending Admin
@Entity
@Table(name = "super_admin")
public class SuperAdmin extends Admin {
    @Override
    public String getRoleName() {
        return "SUPER_ADMIN";
    }
}
```

### Role Determination (Auth Service)

During login, Hibernate performs a single optimized query with `LEFT JOIN`s across all subclass tables:
```sql
SELECT u.*, p.user_id, d.user_id, a.user_id, sa.user_id
FROM users u
LEFT JOIN passenger p ON u.id = p.user_id
LEFT JOIN driver d ON u.id = d.user_id
LEFT JOIN admin a ON u.id = a.user_id
LEFT JOIN super_admin sa ON a.user_id = sa.user_id
WHERE u.email = :email;
```

Based on which join returns a non-null primary key, Hibernate automatically instantiates the correct subclass in JVM memory (`Passenger`, `Driver`, `Admin`, or `SuperAdmin`).

```java
// Completely stateless role check using OOP polymorphism:
String role = user.getRoleName();
```

### Architecture Benefits

1. **Polymorphic Cleanliness:** Eliminates procedural `if-else` blocks and `instanceof` checks in the Java codebase.
2. **Compile-time Type Safety:** Allows writing methods that only accept specific roles (e.g., `void executeDispatch(Admin admin)`), preventing developers from passing standard `User` or `Passenger` objects by mistake.
3. **Database Normalization:** Eliminates duplicate columns and prevents database-level `ENUM` locking during schemas updates or scaling.
4. **Complete Business Segregation:** Corporate roles (Drivers, Admins) are strictly segregated from customers (Passengers) at the class hierarchy level, preventing permission leakage.