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


## 5. Inheritance and Roles

To optimize database scalability and avoid database-level `ENUM` constraints (which block database tables during migrations/schema updates and are detrimental to the scaling of distributed systems), the `role` enum column is completely removed from the `User` entity and the database `users` table. 

Instead, the separation of user roles is replaced by database and class-level relationships, mapping permissions dynamically at runtime. Below, we compare two approaches for modeling this role separation without any database-level role enums.


### Approach 1: Pure Composition (Shared Primary Keys via MapsId)

All roles are modelled as completely independent JPA entities with their own physical database tables. There is no class inheritance (`extends`) in Java.

* **DB Structure:**
  * `users` table acts as the credentials/base info table.
  * `driver`, `admin`, and `super_admin` are role extension tables linked by their Primary Keys (`user_id`) to the `users` table.
* **Java Representation:**
  ```java
  // users table (Base Entity)
  public class User {
      @OneToOne(mappedBy = "user") private Driver driver;
      @OneToOne(mappedBy = "user") private Admin admin;
  }
  
  // admin table
  public class Admin {
      @Id private Long userId;
      @OneToOne @MapsId @JoinColumn(name = "user_id") private User user;
      @OneToOne(mappedBy = "admin") private SuperAdmin superAdmin;
  }
  
  // super_admin table
  public class SuperAdmin {
      @Id private Long userId;
      @OneToOne @MapsId @JoinColumn(name = "user_id") private Admin admin;
  }
  ```
* **Role Determination (AuthService at Login):**
  ```java
  public String determineUserRole(User user) {
      if (user.getAdmin() != null) {
          if (user.getAdmin().getSuperAdmin() != null) return "SUPER_ADMIN";
          return "ADMIN";
      }
      if (user.getDriver() != null) return "DRIVER";
      return "USER";
  }
  ```
* **Pros:** Highly uniform database design where all roles use the exact same `@MapsId` pattern. Straightforward database queries with zero JPA inheritance magic.

---

### Approach 2: Hybrid Class Inheritance (JPA Joined Table + Polymorphic Getter)

Administrative roles utilize Java class inheritance (`extends`) and JPA's `Joined Table` strategy. The role is determined dynamically at runtime via OOP polymorphism. Driver remains a separate composition entity.

* **DB Structure:**
  * `users` is the base table.
  * `admin` table extends `users` (primary key `user_id` is a foreign key to `users.id`).
  * `super_admin` table extends `admin` (primary key `user_id` is a foreign key to `admin.user_id`).
  * Hibernate determines the active subclass automatically by performing a `LEFT JOIN` on these tables at query time (no discriminator column is needed).
* **Java Representation:**
  ```java
  // users table (Base class)
  @Inheritance(strategy = InheritanceType.JOINED)
  public class User {
      @OneToOne(mappedBy = "user") private Driver driver;
      
      public String getRoleName() {
          return (this.driver != null) ? "DRIVER" : "USER";
      }
  }
  
  // admin table (Extends User)
  public class Admin extends User {
      @Override public String getRoleName() { return "ADMIN"; }
  }
  
  // super_admin table (Extends Admin)
  public class SuperAdmin extends Admin {
      @Override public String getRoleName() { return "SUPER_ADMIN"; }
  }
  ```
* **Role Determination (AuthService at Login):**
  ```java
  // Completely stateless-like check using OOP polymorphism:
  String role = user.getRoleName();
  ```
* **Pros:** Elegant object-oriented code mapping in Java. Eliminates procedural `if-else` blocks and `instanceof` checks for administrative roles.