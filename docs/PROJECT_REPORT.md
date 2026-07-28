# 📋 Zpráva o projektu Bus2Holiday

> **Semestrální práce z předmětu Enterprisové aplikace (EAR)**
> **Akademický rok:** 2025/2026

> **Aktuální stav:** Nasaditelná aplikace je modulární monolit Spring Boot s
> odděleným React klientem, PostgreSQL, verzovaným schématem Flyway a RS256 JWT.
> Diagramy mikroservis v kořenovém README představují roadmapu, nikoli současný
> runtime.

---

## 📑 Obsah

- [Popis aplikace](#-popis-aplikace)
- [Struktura aplikace](#-struktura-aplikace)
- [Instalační návod](#-instalační-návod)
- [Zkušenosti získané během projektu](#-zkušenosti-získané-během-projektu)
- [Závěr](#-závěr)

---

## 🚍 Popis aplikace

**Bus2Holiday** je backendový informační systém pro správu mezinárodní autobusové dopravy, inspirovaný platformou FlixBus. Aplikace poskytuje kompletní REST API pro rezervaci jízdenek, správu autobusů, tras, řidičů a uživatelů.

### Hlavní funkcionality

<table>
<tr>
<td width="33%">

#### 👤 Pro zákazníky (USER)
- ✅ Registrace a JWT autentizace
- 🔍 Vyhledávání spojů
- 🎫 Rezervace jízdenek
- 💺 Výběr sedadel
- 💳 Platební operace

</td>
<td width="33%">

#### 🚗 Pro řidiče (DRIVER)
- 📋 Přehled přidělených jízd
- 👥 Seznam cestujících
- ⏰ Správa dostupnosti
- 🔔 Notifikace změn

</td>
<td width="33%">

#### 🔐 Pro administrátory (ADMIN)
- 👥 Správa uživatelů a rolí
- 🚌 Správa autobusového parku
- 🗺️ Definice tras a zastávek
- 📊 Statistiky a tržby

</td>
</tr>
</table>

### 🛠️ Technologický stack

| Kategorie | Technologie | Verze |
|-----------|-------------|-------|
| **Framework** | Spring Boot | 3.5.6 |
| **Databáze** | PostgreSQL | 15+ |
| **ORM** | Spring Data JPA / Hibernate | - |
| **Bezpečnost** | Spring Security + RS256 JWT | JJWT 0.12.3 |
| **Migrace** | Flyway | - |
| **Testování** | JUnit 5 + Testcontainers | - |
| **Build Tool** | Maven Wrapper | - |
| **Java** | OpenJDK | 21 (LTS) |
| **Kontejnerizace** | Docker + Docker Compose | - |
| **Frontend** | React / Vite / Node.js | Node `^20.19.0` nebo `>=22.12.0` |

---

## 🏗️ Struktura aplikace

Aplikace dodržuje klasickou **vícevrstvou (multi-tier) architekturu** enterprise aplikací:

```
bus2holiday/
├── 🎮 controller/          # REST API endpointy (7 controllerů)
│   ├── AuthController
│   ├── BusController
│   ├── DriverController
│   ├── ReservationController
│   ├── RouteController
│   ├── UserController
│   └── DebugController
│
├── ⚙️ service/             # Business logika (7 služeb)
│   └── [BusService, DriverService, ReservationService, ...]
│
├── 💾 dao/                 # Data Access Objects (11 repositářů)
│   └── [BusRepository, UserRepository, TripRepository, ...]
│
├── 📊 model/               # JPA entity (17 entit)
│   ├── User, Driver, Bus
│   ├── Route, RouteStop, Terminal
│   ├── Trip, Reservation
│   └── enums/ (UserRole, BusStatus, TripStatus, ...)
│
├── 📦 dto/                 # Data Transfer Objects (20 DTO)
│   └── mapper/            # MapStruct mappery
│
├── 🔒 security/            # Bezpečnostní vrstva (7 tříd)
│   ├── JwtIssuer
│   ├── JwtVerifier
│   ├── PemUtils
│   ├── UserDetailsServiceImpl
│   └── model/ (UserDetails, LoginStatus)
│
├── ⚠️ exception/           # Vlastní výjimky (6 tříd)
└── 🔧 config/              # Spring konfigurace (3 třídy)
```

### 📐 Datový model - Klíčové vztahy

```mermaid
erDiagram
    USER ||--o| DRIVER : "1:1"
    USER ||--o{ RESERVATION : "1:N"
    TRIP ||--o{ RESERVATION : "1:N"
    ROUTE ||--o{ TRIP : "1:N"
    BUS ||--o{ TRIP : "1:N"
    DRIVER ||--o{ TRIP : "1:N"
    ROUTE ||--o{ ROUTE_STOP : "1:N"
    TERMINAL ||--o{ ROUTE_STOP : "1:N"
    RESERVATION ||--o{ RESERVATION_PASSENGER : "1:N"
    USER ||--o| PASSENGER : "JOINED subtype"

    USER {
        uuid id PK
        string email UK
        string password_hash
        string preferred_currency
    }

    TRIP {
        uuid id PK
        uuid route_id FK
        uuid bus_id FK
        uuid driver_id FK
        decimal price_koefficient
        timestamp departure_datetime
        enum status
    }

    RESERVATION {
        uuid id PK
        uuid user_id FK
        uuid trip_id FK
        string booking_reference UK
        decimal total_amount
        enum status
    }
```

### 🔌 REST API architektura

Všechny endpointy vrací JSON a dodržují RESTful konvence:

| Metoda | Účel | Příklad |
|--------|------|---------|
| `GET` | Čtení dat | `GET /api/buses` |
| `POST` | Vytvoření | `POST /api/buses` |
| `PUT` | Úplná aktualizace | `PUT /api/buses/{id}` |
| `PATCH` | Částečná aktualizace | `PATCH /api/buses/{id}/status` |
| `DELETE` | Smazání | `DELETE /api/buses/{id}` |

> [!NOTE]
> Autorizace je řešena pomocí RS256 JWT tokenů v hlavičce
> `Authorization: Bearer <token>`.

---

## 📥 Instalační návod

### Předpoklady

- ☕ **JDK 21** nebo vyšší
- 📦 **Maven Wrapper** z repositáře (`./mvnw`)
- 🟢 **Node.js `^20.19.0` nebo `>=22.12.0`** pro frontend
- 🐘 **PostgreSQL 15+** (nebo Docker)
- 🔐 **OpenSSL** pro lokální RSA klíče
- 🔧 **Git**

### 📝 Krok 1: Klonování repositáře

```bash
git clone <repository-url>
cd bus2holiday
```

### 🐳 Krok 2: Spuštění databáze

**Varianta A - Docker Compose (doporučeno):**

```bash
mkdir -p .local/keys
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072 \
  -out .local/keys/jwt-private.pem
openssl pkey -in .local/keys/jwt-private.pem -pubout \
  -out .local/keys/jwt-public.pem
chmod 0600 .local/keys/jwt-private.pem
```

Vytvořte ignorovaný soubor `.env`:

```dotenv
POSTGRES_DB=appdb
POSTGRES_USER=app
POSTGRES_PASSWORD=nahodne-vygenerovane-heslo
JWT_PRIVATE_KEY_FILE=./.local/keys/jwt-private.pem
JWT_PUBLIC_KEY_FILE=./.local/keys/jwt-public.pem
```

Poté lze spustit celý stack:

```bash
docker compose config
docker compose up --build
```

Compose publikuje backend na `127.0.0.1:8080`, databázi na
`127.0.0.1:5432` a připojí PEM soubory jako read-only secrets. Privátní
klíč není uložen v repositáři ani zabalen do JAR/image.

**Varianta B - Lokální PostgreSQL:** vytvořte vlastní databázi a uživatele
s náhodným heslem; údaje předejte aplikaci pouze přes proměnné prostředí.

### ⚙️ Krok 3: Konfigurace aplikace

Hlavní konfigurace je YAML v `src/main/resources/application.yml`. Citlivé
hodnoty se do něj nezapisují:

```bash
export SPRING_DATASOURCE_URL='jdbc:postgresql://localhost:5432/bus2holiday'
export SPRING_DATASOURCE_USERNAME='YOUR_USER'
export SPRING_DATASOURCE_PASSWORD='YOUR_PASSWORD'
export JWT_PRIVATE_KEY="file:$PWD/.local/keys/jwt-private.pem"
export JWT_PUBLIC_KEY="file:$PWD/.local/keys/jwt-public.pem"
```

`JWT_PRIVATE_KEY` a `JWT_PUBLIC_KEY` jsou Spring resource locations. Aplikace
používá RS256; výchozí životnost tokenu je `43200000` ms (12 hodin).

### 🚀 Krok 4: Kompilace a spuštění

```bash
./mvnw spring-boot:run
```

✅ Aplikace poběží na **http://localhost:8081**

### 📊 Krok 5: Inicializace testovacích dat

Flyway automaticky aplikuje verzované migrace a Hibernate schéma pouze
validuje. Výchozí profil žádná demo data nenačítá. Velký syntetický dataset je
explicitní vývojová volba:

```bash
export SPRING_PROFILES_ACTIVE=demo
./mvnw spring-boot:run
```

Profil `demo` povolí `data.sql` i `DatabaseSeeder`; v produkci se nesmí používat.

### 🧪 Krok 6: Testování API

**Přihlášení (získání JWT tokenu):**

```bash
curl -X POST http://localhost:8081/api/auth/login \
  -H "Content-Type: application/json" \
  -d '{
    "email": "admin@bus2holiday.com",
    "password": "password123"
  }'
```

**Odpověď:**
```json
{
  "accessToken": "eyJhbGciOiJSUzI1NiIsInR5cCI6IkpXVCJ9...",
  "tokenType": "Bearer",
  "expiresIn": 43200000
}
```

**Příklad - seznam autobusů:**

```bash
curl -X GET http://localhost:8081/api/buses \
  -H "Authorization: Bearer <your-token>"
```

### 📮 Testování pomocí Postman

V adresáři `postman/` najdete připravenou kolekci s ukázkovými požadavky.

### 🐋 Spuštění pomocí Docker Compose

Pro kompletní kontejnerizované prostředí:

```bash
docker compose up --build
```

### ✅ Spuštění testů

```bash
# Unit + integrační testy s Testcontainers
./mvnw test
```

> [!TIP]
> Testcontainers automaticky stáhne PostgreSQL Docker image a spustí izolované testy.

---

## 💡 Zkušenosti získané během projektu

### 4.1 Použité technologie a jejich hodnocení

#### ✅ Spring Boot 3.5.6 (Java 21)

**Výhody:**
- ✔️ Výborná integrace všech Spring modulů
- ✔️ Auto-konfigurace šetří čas
- ✔️ Spring Boot Actuator pro monitoring
- ✔️ Virtual Threads (Java 21) pro lepší škálovatelnost

**Nevýhody:**
- ⚠️ Novější verze → méně řešení na StackOverflow
- ⚠️ Některé knihovny ještě nejsou plně kompatibilní

> [!NOTE]
> **Závěr:** Moderní volba, která se osvědčila. Java 21 LTS je perfektní pro dlouhodobé projekty.

#### ✅ JWT autentizace (io.jsonwebtoken)

Implementace používá RS256: backend podepisuje externě připojeným privátním
RSA klíčem, ověřuje odpovídajícím veřejným klíčem a standardně vydává tokeny na
12 hodin.

**Výhody:**
- ✔️ Stateless autentizace (snadná škálovatelnost)
- ✔️ Token obsahuje všechny potřebné informace
- ✔️ Žádné session → jednodušší deployment

**Nevýhody:**
- ⚠️ Nutnost řešit obnovu tokenů (refresh tokens)
- ⚠️ Složitější revokace tokenů
- ⚠️ Kompromitace privátního klíče vyžaduje rotaci páru a zneplatnění tokenů

**Zkušenost:** Implementace JWT filtru byla náročnější, než jsem čekal - musel jsem řešit správné pořadí Security filter chain.

#### ✅ Spring Data JPA + Hibernate

**Výhody:**
- ✔️ Minimální boilerplate kód
- ✔️ Named Queries pro čitelnost
- ✔️ Validace mapování proti schématu spravovanému Flyway

**Nevýhody:**
- ⚠️ N+1 problém u lazy loading → `@EntityGraph`
- ⚠️ Cyklické reference při JSON serializaci → `@JsonIgnore`

> [!CAUTION]
> **Neočekávaný problém:** `ObjectOptimisticLockingFailureException` při 1:1 vztahu `User-Driver` kvůli špatnému použití `@MapsId`. Řešil jsem odstranění manuálního nastavení `userId` v setterech.

#### ✅ Flyway (Database Migrations)

**Výhody:**
- ✔️ Verzovatelné schema změny
- ✔️ Automatické aplikování migrací

**Nevýhody:**
- ⚠️ Migrace vyžadují dopřednou kompatibilitu a databázový backup
- ⚠️ Automatický rollback není součástí běžného nasazení

**Aktuální řešení:** Flyway je zapnutý ve všech runtime prostředích a je jediným
vlastníkem schématu. Hibernate používá `ddl-auto=validate`. `data.sql` se spouští
pouze s profilem `demo`; produkční start proto nemění schéma mimo verzované
migrace.

#### ✅ Testcontainers

**Výhody:**
- ✔️ Reálná PostgreSQL databáze v testech
- ✔️ Reprodukovatelné prostředí
- ✔️ Izolace mezi testy

**Nevýhody:**
- ⚠️ Pomalejší start testů
- ⚠️ Vyžaduje běžící Docker daemon

#### ✅ Lombok

**Výhody:**
- ✔️ Eliminace getterů/setterů
- ✔️ Šetří stovky řádků kódu

**Nevýhody:**
- ⚠️ IntelliJ IDEA plugin občas selhává
- ⚠️ Debugging je komplikovanější

### 4.2 Neočekávané problémy a jejich řešení

#### 🔴 Problém 1: Circular Reference při JSON serializaci

**Situace:**
Při volání `GET /api/buses` došlo k chybě:

```
StackOverflowError: Infinite recursion (JSON serialization)
Route → RouteStop → Route → RouteStop → ...
```

**Příčina:** Obousměrné JPA vztahy vytvářejí cykly při serializaci.

**Řešení:**

```java
@Entity
public class RouteStop {
    @JsonIgnore
    @ManyToOne
    private Route route;  // neserializuje se
}
```

> [!IMPORTANT]
> **Poučení:** V budoucnu bych používal **DTO pattern** všude - oddělení databázových entit od API responsů.

#### 🔴 Problém 2: 401 Unauthorized při správném hesle

**Příčina:** V `data.sql` byl špatný BCrypt hash.

**Řešení:**

```java
BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
String hash = encoder.encode("password123");
// $2a$10$EjdOlTGGHbKhL6j7mCLxFukCwC6fhvHKfvYi8YEeZtjhxSWt17TDG
```

> [!WARNING]
> **Poučení:** Už nikdy ručně nekopírovat hashe - použít skript nebo Spring Boot CommandLineRunner.

#### 🔴 Problém 3: Flyway Circular Dependency

**Historická situace:**

```
IllegalStateException: Circular dependency
flyway -> entityManagerFactory -> dataSource -> flyway
```

**Současné řešení:** Migrační soubory jsou v `db/migration`, Flyway je zapnutý a
Hibernate schéma pouze validuje. Starší instalace se bezpečně baselineují na V1.

#### 🔴 Problém 4: Testy padaly kvůli Flyway

**Řešení v `src/test/resources/application.properties`:**

```properties
spring.flyway.enabled=false
spring.jpa.hibernate.ddl-auto=create-drop
```

Testovací profil proto ověřuje aplikační vrstvu nad čistým schématem vytvořeným
Hibernate, ale aktuálně neověřuje produkční Flyway řetězec.

### 4.3 Co bych udělal jinak

| # | Změna | Důvod |
|---|-------|-------|
| 1 | **DTO pattern všude** | Nezávislost API na databázi |
| 2 | **MapStruct dříve** | Automatické mapování entit ↔ DTO |
| 3 | **Global Exception Handler** | `@ControllerAdvice` pro konzistentní errors |
| 4 | **OpenAPI/Swagger** | Automatická dokumentace API |
| 5 | **Liquibase místo Flyway** | Lepší podpora rollbacků |
| 6 | **Auditing** | `@CreatedBy`, `@LastModifiedBy` |

### 4.4 Pozitivní překvapení

| Technologie | Překvapení |
|-------------|------------|
| ✨ **Testcontainers** | Integrační testy s reálnou DB jsou jednoduché |
| ✨ **Spring Security** | Po překonání křivky učení je konfigurace elegantní |
| ✨ **JPA Named Queries** | Čitelnější než JPQL v anotacích |

---

## Autoři
- Mykhailo Plokhin
- Ivan Shestachenko

</div>
