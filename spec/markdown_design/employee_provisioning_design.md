# Corporate Employee Provisioning & Account Lifecycle Design

This document specifies the architecture, UI/UX workflow, sequence diagrams, and validation logic for creating corporate accounts (`Driver` and `Admin`) strictly through the **SuperAdmin** management interface in the Omnibus system.

---

## 1. Domain Model & Access Control Scope

### 1.1 Authority & Architectural Scope
- **SuperAdmin Only:** Corporate account creation (`Driver` and `Admin`) is strictly restricted to users holding the `SUPER_ADMIN` role (`@PreAuthorize("hasRole('SUPER_ADMIN')")`). Regular `Admin` users cannot provision employee accounts.
- **SuperAdmin Account Provisioning (Out of Scope for API):** Creating `SUPER_ADMIN` accounts is strictly out of functional API/UI scope. Initial `SuperAdmin` identities are pre-seeded at system initialization via code/repository migrations (SQL seeds in git). No REST endpoint exists for creating `SuperAdmin` users.
- **Module Placement & Controller Strategy:** 
  - Employee corporate account provisioning (`POST /api/fleet/drivers` and `POST /api/fleet/admins`) belongs to the **`Fleet Management Module`** (`FleetController.java` & `FleetService.java`).
  - User authentication, token session lifecycle, token revocation (bans), and self-profile queries belong to the **`Auth & Identity Module`** (`AuthController.java`).
  - Office and regional branch management (`offices` table & `Office` entity) belongs to the **`Geography & Routing Module`** (`GeographyController.java`). The admin creation form fetches the available offices dropdown via `GET /api/geography/offices` (which is restricted to `ROLE_SUPER_ADMIN`).
- **Endpoints in `Fleet Management Module` (`FleetController`):**
  - `POST /api/fleet/drivers` — Provisions a Driver corporate account (`SUPER_ADMIN` restricted)
  - `POST /api/fleet/admins` — Provisions an Admin corporate account (`SUPER_ADMIN` restricted)
  - `GET /api/fleet/employees/drivers/{driverId}/trips` — Fetches assigned trips by driver (`DRIVER` for own trips, `ADMIN` / `SUPER_ADMIN` for any driver)
- **Endpoints in `Auth & Identity Module` (`AuthController`):**
  - `POST /api/auth/register` — Public passenger signup (`Guest`)
  - `POST /api/auth/login` — Authentication & JWT issuing (`Guest`)
  - `PUT /api/auth/users/{userId}/ban-status` — Update user ban status (`ADMIN` / `SUPER_ADMIN`)
  - `GET /api/auth/me` — View own profile (Accessible to all authenticated users: `isAuthenticated()`)
  - `PUT /api/auth/me` — Update own profile (`ROLE_PASSENGER` restricted)
- **Cross-Module Endpoint in `Geography & Routing Module` (`GeographyController`):**
  - `GET /api/geography/offices` — Fetches list of all corporate offices (`SUPER_ADMIN` restricted) used to populate the office selection dropdown in the Admin provisioning UI.
- **Account Segregation:** Employee credentials are model-level segregated from public `Passenger` accounts. Employees cannot be registered through public signup endpoints (`/api/auth/register`).

### 1.2 Corporate Email Domain Specifications
To prevent identity spoofing, enforce brand consistency, and restrict employee logins to corporate-issued identities, email creation strictly validates against predefined corporate subdomains:

| Account Type | Mandatory Email Domain | Provisioning Mechanism | Example Valid Email |
| :--- | :--- | :--- | :--- |
| **Driver (`DRIVER`)** | `@driver.omnibus.com` | SuperAdmin API (`POST /api/fleet/drivers`) | `m.schumacher@driver.omnibus.com` |
| **Admin (`ADMIN`)** | `@admin.omnibus.com` | SuperAdmin API (`POST /api/fleet/admins`) | `a.disp@admin.omnibus.com` |
| **SuperAdmin (`SUPER_ADMIN`)** | `@admin.omnibus.com` | Pre-seeded in DB / Repository Migrations | `sys.root@admin.omnibus.com` |

---

## 2. Frontend UX & Navigation Flow

Instead of a single combined form with a role toggle, the UI provides **two dedicated, role-specific creation forms** accessed directly from their respective list views in the **`Fleet Management Module`**:

### 2.1 Admin Creation Flow
1. **Entry Point (All Admins Page):** The SuperAdmin navigates to the All Admins management view (`GET /api/fleet/admins` with optional office filters) and clicks the `[ + Create Admin ]` button.
2. **Dedicated Admin Form (`CreateAdminView`):**
   - Displays fields: Username/Email Prefix (auto-appends `@admin.omnibus.com`), Initial Password, First Name, Last Name, Phone, and Office selection dropdown.
   - On component mount, the form dispatches `GET /api/geography/offices` (authenticated with `ROLE_SUPER_ADMIN`) to populate the Office dropdown dynamically.
3. **Form Submission:** Submitting sends `POST /api/fleet/admins` to the `Fleet Management Module`.

### 2.2 Driver Creation Flow
1. **Entry Point (All Drivers Page):** The SuperAdmin navigates to the All Drivers management view (`GET /api/fleet/drivers` with availability/license filters) and clicks the `[ + Create Driver ]` button.
2. **Dedicated Driver Form (`CreateDriverView`):**
   - Displays fields: Username/Email Prefix (auto-appends `@driver.omnibus.com`), Initial Password, First Name, Last Name, Phone, `Driver License Number` (required), and `License Expiry Date` (required).
3. **Form Submission:** Submitting sends `POST /api/fleet/drivers` to the `Fleet Management Module`.

### 2.1 Admin Office Association via `Office` Entity (`offices` table)
To enable dynamic creation of new regional offices via the SuperAdmin UI at runtime without recompiling code, offices are stored in a dedicated database table (`offices`) managed by the **`Geography & Routing Module`** (`GeographyController.java`). 

During Admin account creation, the React SPA queries `GET /api/geography/offices` (restricted to `ROLE_SUPER_ADMIN`) to populate the office selection dropdown dynamically.

```sql
-- Database schema for offices (managed by Geography & Routing Module):
CREATE TABLE IF NOT EXISTS offices (
    id BIGSERIAL PRIMARY KEY,
    name VARCHAR(100) NOT NULL UNIQUE,
    city VARCHAR(100),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- Schema update for admin table in PostgreSQL:
ALTER TABLE admin ADD COLUMN office_id BIGINT REFERENCES offices(id);
```

### 2.2 Role-Specific DTOs

#### Driver Request DTO (`CreateDriverRequest.java`)
```java
public class CreateDriverRequest {

    @NotBlank(message = "Email is required")
    @Email(message = "Malformed email address")
    private String email;

    @NotBlank(message = "Initial password is required")
    @Size(min = 8, message = "Password must be at least 8 characters")
    private String password;

    @NotBlank(message = "First name is required")
    private String firstName;

    @NotBlank(message = "Last name is required")
    private String lastName;

    @NotBlank(message = "Phone number is required")
    private String phone;

    @NotBlank(message = "Driver license number is required for Driver accounts")
    private String driverLicenseNumber;

    @NotNull(message = "License expiry date is required for Driver accounts")
    private LocalDate licenseExpiryDate;

    // Getters and setters...
}
```

#### Admin Request DTO (`CreateAdminRequest.java`)
```java
public class CreateAdminRequest {

    @NotBlank(message = "Email is required")
    @Email(message = "Malformed email address")
    private String email;

    @NotBlank(message = "Initial password is required")
    @Size(min = 8, message = "Password must be at least 8 characters")
    private String password;

    @NotBlank(message = "First name is required")
    private String firstName;

    @NotBlank(message = "Last name is required")
    private String lastName;

    @NotBlank(message = "Phone number is required")
    private String phone;

    @NotNull(message = "Office selection is required")
    private Long officeId; // Required foreign key referencing offices table

    // Getters and setters...
}
```

---

## 3. Backend Validation & Service Execution

### 3.1 Controller Routing (`FleetController.java`)
```java
@RestController
@RequestMapping("/api/fleet")
public class FleetController {

    private final FleetService fleetService;

    public FleetController(FleetService fleetService) {
        this.fleetService = fleetService;
    }

    @PostMapping("/drivers")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<DriverResponse> createDriver(@Valid @RequestBody CreateDriverRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(fleetService.createDriver(request));
    }

    @PostMapping("/admins")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<AdminResponse> createAdmin(@Valid @RequestBody CreateAdminRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(fleetService.createAdmin(request));
    }
}
```

### 3.2 Service Business Logic (`FleetService.java`)
```java
@Service
@Transactional
public class FleetService {

    private final UserRepository userRepository;
    private final DriverRepository driverRepository;
    private final AdminRepository adminRepository;
    private final OfficeRepository officeRepository;
    private final PasswordEncoder passwordEncoder;

    public DriverResponse createDriver(CreateDriverRequest request) {
        if (!isValidCorporateEmail("DRIVER", request.getEmail())) {
            throw new InvalidCorporateEmailException("Email for DRIVER role must end with '@driver.omnibus.com'");
        }

        if (userRepository.existsByEmail(request.getEmail())) {
            throw new UserAlreadyExistsException("Account with this email already exists");
        }

        Driver driver = new Driver();
        driver.setEmail(request.getEmail());
        driver.setPasswordHash(passwordEncoder.encode(request.getPassword()));
        driver.setFirstName(request.getFirstName());
        driver.setLastName(request.getLastName());
        driver.setPhone(request.getPhone());
        driver.setLicenseNumber(request.getDriverLicenseNumber());
        driver.setLicenseExpiry(request.getLicenseExpiryDate());
        driver.setAvailable(true);

        return driverMapper.toResponse(driverRepository.save(driver));
    }

    public AdminResponse createAdmin(CreateAdminRequest request) {
        if (!isValidCorporateEmail("ADMIN", request.getEmail())) {
            throw new InvalidCorporateEmailException("Email for ADMIN role must end with '@admin.omnibus.com'");
        }

        if (userRepository.existsByEmail(request.getEmail())) {
            throw new UserAlreadyExistsException("Account with this email already exists");
        }

        Office office = officeRepository.findById(request.getOfficeId())
            .orElseThrow(() -> new ResourceNotFoundException("Office not found with ID: " + request.getOfficeId()));

        Admin admin = new Admin();
        admin.setEmail(request.getEmail());
        admin.setPasswordHash(passwordEncoder.encode(request.getPassword()));
        admin.setFirstName(request.getFirstName());
        admin.setLastName(request.getLastName());
        admin.setPhone(request.getPhone());
        admin.setOffice(office);

        Admin savedAdmin = adminRepository.save(admin);
        return adminMapper.toResponse(savedAdmin);
    }

    private boolean isValidCorporateEmail(String role, String email) {
        if (email == null) {
            return false;
        }
        String expectedDomain = "DRIVER".equalsIgnoreCase(role) ? "@driver.omnibus.com" : "@admin.omnibus.com";
        return email.toLowerCase().endsWith(expectedDomain);
    }
}
```

---

## 4. REST API Specifications

### Endpoint 1: `POST /api/fleet/drivers`
**Authorization:** `Bearer <JWT>` (`ROLE_SUPER_ADMIN`)

#### Request Payload (`CreateDriverRequest`):
```json
{
  "email": "schumacher@driver.omnibus.com",
  "password": "TempPassword#2026",
  "firstName": "Michael",
  "lastName": "Schumacher",
  "phone": "+380501234567",
  "driverLicenseNumber": "AB123456",
  "licenseExpiryDate": "2030-12-31"
}
```

#### Success Response (`201 Created` - `DriverResponse`):
```json
{
  "id": 1042,
  "role": "DRIVER",
  "email": "schumacher@driver.omnibus.com",
  "firstName": "Michael",
  "lastName": "Schumacher",
  "phone": "+380501234567",
  "driverLicenseNumber": "AB123456",
  "licenseExpiryDate": "2030-12-31",
  "isAvailable": true,
  "createdAt": "2026-08-04T14:50:00Z"
}
```

---

### Endpoint 2: `POST /api/fleet/admins`
**Authorization:** `Bearer <JWT>` (`ROLE_SUPER_ADMIN`)

#### Request Payload (`CreateAdminRequest`):
```json
{
  "email": "a.dispatcher@admin.omnibus.com",
  "password": "TempPassword#2026",
  "firstName": "Alex",
  "lastName": "Dispatcher",
  "phone": "+380507654321",
  "officeId": 2
}
```

#### Success Response (`201 Created` - `AdminResponse`):
```json
{
  "id": 1043,
  "role": "ADMIN",
  "email": "a.dispatcher@admin.omnibus.com",
  "firstName": "Alex",
  "lastName": "Dispatcher",
  "phone": "+380507654321",
  "officeId": 2,
  "officeName": "Prague Central Branch",
  "createdAt": "2026-08-04T14:50:05Z"
}
```
