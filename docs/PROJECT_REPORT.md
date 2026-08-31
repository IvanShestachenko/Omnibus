# 📋 Zpráva o projektu Bus2Holiday

> **Semestrální práce z předmětu Enterprisové aplikace (EAR)**
> **Akademický rok:** 2025/2026

> **Aktuální stav:** Nasaditelný systém tvoří modulární Spring Boot Core,
> samostatná Payment Service a Spring Cloud API Gateway s odděleným React klientem.
> PostgreSQL, Redis, Kafka a Debezium zajišťují persistenci, distribuované timeouty,
> CDC invalidaci cache, asynchronní dokončení plateb a refund outbox. Runtime lze
> spustit celý přes Docker Compose; k3s manifesty nasazují API a infrastrukturu,
> zatímco frontend se publikuje samostatně.

---

## 📑 Obsah

- [Popis aplikace](#-popis-aplikace)
- [Struktura aplikace](#-struktura-aplikace)
- [Instalační návod](#-instalační-návod)
- [Zkušenosti získané během projektu](#-zkušenosti-získané-během-projektu)
- [Závěr](#-závěr)

---

## 🚍 Popis aplikace

**Bus2Holiday** je informační systém pro správu mezinárodní autobusové dopravy, inspirovaný platformou FlixBus. React klient používá jednotné REST API pro vyhledávání spojů, rezervaci a placení jízdenek a pro správu autobusů, tras, řidičů a uživatelů.

### Hlavní funkcionality

<table>
<tr>
<td width="33%">

#### 👤 Pro zákazníky (PASSENGER)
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

</td>
<td width="33%">

#### 🔐 Pro administrátory (ADMIN)
- 👥 Správa uživatelů a rolí
- 🚌 Správa autobusového parku
- 🗺️ Definice tras a zastávek

</td>
</tr>
</table>

### 🛠️ Technologický stack

| Kategorie | Technologie | Verze |
|-----------|-------------|-------|
| **Framework** | Spring Boot | 3.5.6 |
| **Databáze** | PostgreSQL | 15 |
| **ORM** | Spring Data JPA / Hibernate | - |
| **API Gateway** | Spring Cloud Gateway | 2025.0.3 |
| **Bezpečnost** | Spring Security + RS256 JWT | JJWT 0.12.3 |
| **Migrace** | Flyway | - |
| **Distribuované timeouty** | Redis | 7.2 |
| **Event streaming** | Apache Kafka | 4.1.2 |
| **Change Data Capture** | Debezium Connect | 3.5.2.Final |
| **Lokální cache** | Caffeine | Spring Boot managed |
| **Testování** | JUnit 5 + Testcontainers | - |
| **Build Tool** | Maven Wrapper | - |
| **Java** | OpenJDK | 21 (LTS) |
| **Kontejnerizace / orchestrace** | Docker Compose + k3s/k3d | - |
| **Frontend** | React / Vite / Node.js | Node `^20.19.0` nebo `>=22.12.0` |

---

## 🏗️ Struktura aplikace

Aplikace kombinuje několik nasaditelných komponent. Core si zachovává klasickou
**vícevrstvou (multi-tier) architekturu**, zatímco Gateway a Payment Service tvoří
samostatné Spring Boot aplikace:

```
nss/
├── src/main/java/...       # modulární Core: controller, service, dao, model, security
├── payment-service/        # dvoufázová platba, mock provider, refund consumer
├── gateway/                # routování, CORS, trace ID, JWT a rate limiting
├── frontend/               # React/Vite SPA
├── deploy/debezium/        # CDC routování PostgreSQL WAL do Kafka topics
├── k8s/                    # k3s manifesty, Ingress a HPA
└── docker-compose.yml      # kompletní lokální a Oracle runtime
```

Veškerý externí API provoz vstupuje přes Gateway. `/api/payments/**` směřuje do
Payment Service a ostatní `/api/**` do Core. Payment Service ověřuje rezervaci
přímým interním voláním Core se service tokenem. Obě aplikace používají jeden
PostgreSQL server, ale Payment Service vlastní samostatné schéma `payment_service`.
Debezium publikuje změny z WAL do Kafka; Core tak potvrzuje dokončené platby a
Payment Service zpracovává refund commands a uzavření rezervací bez synchronního
cross-service zápisu.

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
        bigint id PK
        string email UK
        string password_hash
        string preferred_currency
    }

    TRIP {
        bigint id PK
        bigint route_id FK
        bigint bus_id FK
        bigint driver_id FK
        decimal price_koefficient
        timestamp departure_datetime
        enum status
    }

    RESERVATION {
        bigint id PK
        bigint user_id FK
        bigint trip_id FK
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
INTERNAL_SYSTEM_TOKEN=replace-with-at-least-32-random-characters
JWT_PRIVATE_KEY_FILE=./.local/keys/jwt-private.pem
JWT_PUBLIC_KEY_FILE=./.local/keys/jwt-public.pem
COMPOSE_PROFILES=dev
VITE_API_BASE_URL=http://localhost:8080/api
SPRING_PROFILES_ACTIVE=demo
```

Poté lze spustit celý stack:

```bash
docker compose config
docker compose up --build
```

Ve vývojovém profilu Compose publikuje React klient na `127.0.0.1:5173` a API
Gateway na `127.0.0.1:8080`. Core (`8081`), Payment Service (`8082`) a Debezium
Connect (`8083`) mají pouze diagnostické loopback bindingy; databáze je dostupná
na `127.0.0.1:5432`. PEM soubory se připojují jako read-only secrets. Privátní
klíč dostává pouze Core a není uložen v repositáři ani zabalen do JAR/image.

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
export INTERNAL_SYSTEM_TOKEN='replace-with-at-least-32-random-characters'
```

`JWT_PRIVATE_KEY` a `JWT_PUBLIC_KEY` jsou Spring resource locations. Aplikace
používá RS256; výchozí životnost tokenu je `43200000` ms (12 hodin).

### 🚀 Krok 4: Kompilace a spuštění

```bash
./mvnw spring-boot:run
```

✅ Samostatně spuštěný Core poběží na **http://localhost:8081**. V kompletním
Compose stacku používá klient výhradně Gateway na **http://localhost:8080**.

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

Následující příkazy předpokládají kompletní Compose stack. Při samostatném Maven
startu Core nahraďte port Gateway `8080` přímým diagnostickým portem `8081`.

**Přihlášení (získání JWT tokenu):**

```bash
curl -X POST http://localhost:8080/api/auth/login \
  -H "Content-Type: application/json" \
  -d '{
    "email": "user.1@omnibus.com",
    "password": "password123"
  }'
```

**Odpověď:**
```json
{
  "accessToken": "eyJhbGciOiJSUzI1NiIsInR5cCI6IkpXVCJ9...",
  "tokenType": "Bearer",
  "user": {
    "email": "user.1@omnibus.com",
    "role": "Passenger"
  }
}
```

Odpověď je zde zkrácena; objekt `user` obsahuje také ID, jméno, kontaktní údaje,
preferovanou měnu, zemi a avatar.

**Příklad - vlastní rezervace:**

```bash
curl -X GET http://localhost:8080/api/reservations \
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

**Nevýhody:**
- ⚠️ Novější verze → méně řešení na StackOverflow
- ⚠️ Některé knihovny ještě nejsou plně kompatibilní

> [!NOTE]
> **Závěr:** Moderní volba, která se osvědčila. Java 21 LTS je perfektní pro dlouhodobé projekty.

#### ✅ JWT autentizace (io.jsonwebtoken)

Implementace používá RS256: Core podepisuje token externě připojeným privátním
RSA klíčem a standardně jej vydává na 12 hodin. Core, Gateway a Payment Service
ověřují odpovídajícím veřejným klíčem; privátní klíč ostatní služby nedostávají.

**Výhody:**
- ✔️ Stateless autentizace (snadná škálovatelnost)
- ✔️ Token obsahuje všechny potřebné informace
- ✔️ Žádné session → jednodušší deployment

**Nevýhody:**
- ⚠️ Nutnost řešit obnovu tokenů (refresh tokens)
- ⚠️ Složitější revokace tokenů
- ⚠️ Kompromitace privátního klíče vyžaduje rotaci páru a zneplatnění tokenů

**Zkušenost:** Implementace autentizace byla náročnější, než jsem čekal - bylo
nutné sladit samostatné security chains v Gateway, Core a Payment Service.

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
| 3 | **Sjednotit error envelope** | Gateway, Core a Payment Service dnes vracejí různé formáty chyb |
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

## 🧭 Závěr

Bus2Holiday dnes demonstruje kompletní rezervační vertikálu od React klienta přes
Gateway a modulární Core až po samostatnou Payment Service. Distribuované části
nejsou pouze diagramem: Redis koordinuje timeouty rezervací a Debezium s Kafka
zajišťují invalidaci cache, dokončení plateb a kompenzační refund flow.

Nasazení zůstává záměrně výukové. Platební provider je deterministický mock a
Compose i k3s používají single-node PostgreSQL, Redis a Kafka bez vysoké
dostupnosti. Pro reálný provoz by bylo nutné doplnit skutečný payment sandbox,
webhook/reconciliation procesy, monitoring consumer lag, síťové politiky a
zálohovací strategii.

---

## Autoři
- Mykhailo Plokhin
- Ivan Shestachenko
