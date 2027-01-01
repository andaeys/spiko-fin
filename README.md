# `spiko-fin`

Multi-product investment fintech backend built with **Spring Boot 4.1.3**, **Kotlin 2.3.21**, and **Java 21 (Virtual Threads)** as a strict **Modular Monolith with Hexagonal (Ports & Adapters) Architecture**.

> **Current Version**: `0.1.0-SNAPSHOT` (`build.gradle.kts`) · **API Version**: `v1` (`OpenApiConfig.kt`)
> **Release Status**: Phase 8 release hardening in progress (`v1.0.0` release tagging is pending final review).

---

## Core Fintech Guarantees

- **Stateless RS256 Auth & Session Hardening**: Asymmetric **RS256 JWT** access tokens (`NimbusJwtEncoder` / `NimbusJwtDecoder`, `>= 2048`-bit RSA keys, ephemeral keys disabled in `application.yml` and `prod`), **Argon2id** password hashing, **rotating refresh tokens** with row-locked reuse detection (`TOKEN_REUSE_DETECTED` family revocation), and fail-closed **Redis JTI denylist** for instant logout revocation.
- **Immutable Double-Entry Ledger**: Append-only `ledger_transactions` and `ledger_entries` tables enforced in both domain logic (`SUM(debits) == SUM(credits)`, `>= 2` legs, matching currency) and PostgreSQL `V3` `BEFORE UPDATE OR DELETE` triggers (`prevent_ledger_mutation()`). Includes live dual-invariant reconciliation via `GET /api/v1/admin/ledger/reconcile`.
- **Deadlock-Free Concurrency & DB Constraints**: Canonical ascending unsigned UUID pessimistic locking (`CanonicalLockOrder`: `cash_accounts` by `account_id ASC`, then `portfolio_holdings` by `(user_id, product_id) ASC`), transaction-scoped **`SET LOCAL lock_timeout = '5000ms'`** (`PostgresLockTimeout`), optimistic `@Version` checks on mutable aggregates, and PostgreSQL **`V7`** `CHECK` constraints hardening `investment_orders` and `portfolio_holdings`.
- **PostgreSQL-Backed Transactional Idempotency**: Atomic `INSERT ... ON CONFLICT DO NOTHING` claims on `(user_id, idempotency_key)` with canonical SHA-256 request payload hashing, replay headers (`Idempotency-Replayed: true`), and `422` conflict detection on key reuse with altered payloads.
- **Transactional Outbox**: Domain events (`DepositCompleted`, `WithdrawalCompleted`, `BuyOrderExecuted`, `SellOrderExecuted`, `ProductCreated`, `ProductNavUpdated`, `ProductStatusUpdated`) are written to `outbox_events` in the same ACID database transaction as business state changes.
- **Centralized Financial Rounding (ArchUnit Enforced)**: Every rounding and division operation routes exclusively through `FinancialRounding` (`HALF_EVEN` Banker's Rounding, scale `4` money/fees/percentages, scale `8` NAV/units, `DOWN`-truncated buy units, `MathContext.DECIMAL128` intermediates). Direct `RoundingMode` or `BigDecimal.setScale` usage outside `FinancialRounding` fails the build via `ArchitectureRulesTest`. Plain-string `BigDecimal` JSON serialization prevents IEEE-754 float drift.
- **OpenTelemetry & Grafana LGTM Observability**: Native `spring-boot-starter-opentelemetry` exporting traces, metrics, and logs over OTLP to `grafana/otel-lgtm` (Tempo, Prometheus/Mimir, Loki) with `datasource-micrometer` SQL spans, MDC correlation (`requestId`, `traceId`, `spanId`, `userId`), PII/secret masking, and a pre-provisioned **16-panel Grafana dashboard** (`spiko-fin-overview`).

---

## Technology Stack

Versions verified against [`gradle/libs.versions.toml`](gradle/libs.versions.toml), [`build.gradle.kts`](build.gradle.kts), and [`docker-compose.yml`](docker-compose.yml).

| Category | Technology | Version |
| :--- | :--- | :--- |
| **Runtime** | Eclipse Temurin JDK / JRE (Virtual Threads enabled) | `21` |
| **Language** | Kotlin (`-Xjsr305=strict`) | `2.3.21` |
| **Framework** | Spring Boot (WebMVC, Data JPA, Flyway, Validation, Security, OAuth2 Resource Server, Data Redis, Actuator, OpenTelemetry, AspectJ) | `4.1.3` |
| **Dependency Management** | Spring Dependency Management Plugin | `1.1.7` |
| **JSON Serialization** | Jackson 3 (`tools.jackson.module:jackson-module-kotlin`, plain-string `BigDecimal`) | Managed by Boot BOM |
| **Database** | PostgreSQL (`postgres:17-alpine`) + Flyway PostgreSQL | `17` |
| **Cache / Rate Limit / Denylist** | Redis (`redis:7-alpine`, atomic Lua sliding-window script, O(1) epoch cache) | `7` |
| **Crypto & IDs** | BouncyCastle (`bcprov-jdk18on`, Argon2id) / `java-uuid-generator` (UUIDv7) | `1.80` / `5.2.0` |
| **API Documentation** | Springdoc OpenAPI WebMVC UI (OpenAPI 3.1) | `3.2.1` |
| **Observability** | `datasource-micrometer-spring-boot` / `opentelemetry-logback-appender` / `kotlin-logging-jvm` / `grafana/otel-lgtm` | `2.1.1` / `2.28.1-alpha` / `8.0.7` / `latest` |
| **Exporters (Compose)** | `prometheuscommunity/postgres-exporter` / `gcr.io/cadvisor/cadvisor` | `v0.16.0` / `v0.55.1` |
| **Testing** | JUnit 5, Testcontainers (PostgreSQL & Redis), MockK, ArchUnit | MockK `1.14.12` / ArchUnit `1.5.1` |
| **Quality Gates** | Ktlint Gradle Plugin / Detekt / JaCoCo (`>= 90%` line coverage on `domain` & `application/service`) | `14.2.0` / `1.23.8` / `0.8.13` |

---

## Architecture Overview

```mermaid
flowchart TB
    Client["REST Client / Swagger UI"]

    subgraph Edge["HTTP Edge & Security Pipeline"]
        Corr["CorrelationIdFilter (requestId / traceId)"]
        RL["RateLimitingFilter (Redis Lua Sliding Window)"]
        Sec["SecurityConfig (RS256 JWT + RBAC + MdcUserContextFilter)"]
    end

    subgraph App["spiko-fin Modular Monolith (Spring Boot 4.1.3 / Java 21)"]
        Auth["auth"]
        Account["account"]
        Product["product"]
        Order["order"]
        Portfolio["portfolio"]
        Ledger["ledger"]
        Shared["shared (FinancialRounding, Idempotency, Outbox, ApiResponse)"]
    end

    subgraph Infra["Data & Cache"]
        PG[("PostgreSQL 17 (ACID + V3 Triggers + V7 Checks)")]
        Redis[("Redis 7 (Rate Limit, JTI Denylist, Epoch Cache)")]
    end

    subgraph Obs["Observability (grafana/otel-lgtm)"]
        OTLP["OTel Collector (:4317 gRPC / :4318 HTTP)"]
        Grafana["Grafana UI (:3000) — 16-Panel Dashboard"]
        PGExp["postgres-exporter (:9187)"]
        CAdv["cAdvisor (:8081)"]
    end

    Client --> Corr --> RL --> Sec
    Sec --> Auth
    Sec --> Account
    Sec --> Product
    Sec --> Order
    Sec --> Portfolio
    Sec --> Ledger

    Order --> Account
    Order --> Portfolio
    Order --> Product
    Order --> Ledger
    Portfolio --> Account
    Portfolio --> Product
    Auth --> Account
    Account --> Ledger

    Auth --> Shared
    Account --> Shared
    Product --> Shared
    Order --> Shared
    Portfolio --> Shared
    Ledger --> Shared

    RL --> Redis
    Auth --> Redis
    Product --> Redis

    App --> PG
    App -- "OTLP Traces, Metrics, Logs" --> OTLP
    OTLP --> Grafana
    PGExp --> Grafana
    CAdv --> Grafana
```

### Hexagonal Modules

Cross-module communication is restricted strictly to inbound `application/port/in` contracts and pure `domain` types, enforced automatically by `ArchitectureRulesTest`.

| Module | Package | Responsibility |
| :--- | :--- | :--- |
| **`shared`** | `com.spiko.fin.shared` | `FinancialRounding`, `Money`, `Quantity`, UUIDv7 inline IDs, sealed `DomainException` / `ErrorCode`, `ApiResponse<T>` / `PageResponse<T>`, `GlobalExceptionHandler`, `RateLimitingFilter`, `IdempotencyService`, `OutboxEventPublisher`, `CanonicalLockOrder`, `PostgresLockTimeout`, RS256 `JwtKeyConfig`, `SecurityConfig`, `FintechMetrics`, `AuditLogger`, `SensitiveDataMasker`. |
| **`auth`** | `com.spiko.fin.auth` | Investor registration (atomically provisions `0.0000 USD` cash wallet), Argon2id login, RS256 JWT issuance, row-locked refresh token rotation with family revocation on reuse, instant logout via Redis JTI denylist, `/api/v1/auth/me`. |
| **`ledger`** | `com.spiko.fin.ledger` | Immutable double-entry journal (`USER_CASH`, `SYSTEM_CASH_CLEARING`, `SYSTEM_INVESTMENT_POOL`, `SYSTEM_FEE_REVENUE`), mandatory-tx balanced posting (`>= 2` legs), paginated investor ledger history, and dual-invariant reconciliation (`ADMIN` / `AUDITOR`). |
| **`account`** | `com.spiko.fin.account` | Investor cash wallet balances, idempotent `deposit` / `withdraw` with canonical locking, and additive `TradeCashSettlementPort` seam for `order` BUY/SELL settlement. |
| **`product`** | `com.spiko.fin.product` | Multi-product catalog (`MONEY_MARKET`, `BOND`, `MUTUAL_FUND`, `EQUITY`, `GOLD`), append-only NAV price history, admin CRUD with optimistic `@Version` locking, and zero-`KEYS`/`SCAN` Redis O(1) epoch caching with `afterCommit()` invalidation. |
| **`portfolio`** | `com.spiko.fin.portfolio` | Real-time mark-to-market holdings valuation, all-in net weighted-average cost basis, cumulative realized P&L (retained on closed positions), net worth, and asset allocation breakdown by `ProductType`. |
| **`order`** | `com.spiko.fin.order` | Atomic idempotent `BUY` / `SELL` execution engine, fee basis-point pricing, 3-leg (`fee > 0`) / 2-leg (`fee == 0`) ledger postings, race-safe first-buy holding initialization, and owner-scoped paginated order history. |

---

## Quickstart

### Prerequisites

- **JDK 21** (e.g., Eclipse Temurin 21) with `JAVA_HOME` configured
- **Docker Desktop / Docker Engine** with **Docker Compose v2**
- **PowerShell 5.1+** (Windows) or **Bash** (Linux / macOS)

### Option A — Local Docker Infrastructure + Gradle `bootRun`

1. Start PostgreSQL 17, Redis 7, Grafana LGTM, `postgres-exporter`, and `cAdvisor`:

   ```powershell
   docker compose up -d postgres redis otel-lgtm postgres-exporter cadvisor
   ```

2. Run the application with the `local` profile (maps to PostgreSQL on `localhost:5433` via `SPIKO_DB_URL` if using Compose's default host port):

   ```powershell
   $env:SPIKO_DB_URL = "jdbc:postgresql://localhost:5433/spiko_fin"
   .\gradlew.bat bootRun --args="--spring.profiles.active=local"
   ```

   On Linux / macOS:

   ```bash
   SPIKO_DB_URL="jdbc:postgresql://localhost:5433/spiko_fin" \
     ./gradlew bootRun --args="--spring.profiles.active=local"
   ```

   > **Tip**: `application-local.yml` enables `allow-ephemeral-key-generation: true` (in-memory RS256 keypair, convenient for local dev), `100%` trace sampling, `10s` metric export step, and `show-details: always` on `/actuator/health`.

### Option B — Full Standalone Multi-Stage Docker Build & Compose Up

```powershell
# Build the standalone multi-stage runtime image (non-root user, Temurin 21 JRE Alpine)
docker build -t spiko-fin:local .

# Launch the complete stack including spiko-fin-app on http://127.0.0.1:8080
docker compose up -d
```

To inspect container health:

```powershell
docker compose ps
curl.exe -sf http://127.0.0.1:8080/actuator/health
```

> **Note**: Stop `spiko-fin-app` (`docker compose stop app`) before running `bootRun` on port `8080`, or override `--server.port=8082`.

---

## Configuration & Environment Variables

All values below are verified verbatim against [`src/main/resources/application.yml`](src/main/resources/application.yml), [`application-local.yml`](src/main/resources/application-local.yml), [`application-prod.yml`](src/main/resources/application-prod.yml), and [`docker-compose.yml`](docker-compose.yml).

### Profile Differences

| Setting | Base (`application.yml`) | `local` (`application-local.yml`) | `prod` (`application-prod.yml`) |
| :--- | :--- | :--- | :--- |
| **DB Password Default** | *(empty — must supply)* | `spiko_local_dev` | *(must supply via `SPIKO_DB_PASSWORD`)* |
| **Actuator Health Details** | `when-authorized` | `always` | `never` |
| **OTel Trace Sampling** | `${OTEL_TRACES_SAMPLER_ARG:0.1}` | `1.0` | `${OTEL_TRACES_SAMPLER_ARG:0.1}` |
| **OTel Metrics Export Step** | `15s` | `10s` | `15s` |
| **Swagger / OpenAPI Docs** | Enabled | Enabled | **Disabled** (`false`) |
| **Log Format & Levels** | Default console | `com.spiko.fin: DEBUG`, `org.hibernate.SQL: DEBUG` | Structured JSON `ecs`, `com.spiko.fin: INFO`, `org.hibernate.SQL: WARN` |
| **Ephemeral RS256 Keys** | `false` (fail-fast) | `true` | **`false`** (fail-fast if PEM missing) |

### Environment Variables Matrix

| Variable | Default (`application.yml`) | Compose Override (`app`) | Purpose |
| :--- | :--- | :--- | :--- |
| `SPRING_PROFILES_ACTIVE` | *(none)* | `local` | Active Spring profile (`local` or `prod`). |
| `SERVER_PORT` | `8080` | `8080` | HTTP listen port. |
| `SPIKO_ENV` | `local` | *(base default)* | OTel `deployment.environment` resource attribute. |
| `SPIKO_FORWARD_HEADERS_STRATEGY` | `none` | *(base default)* | Reverse-proxy forwarded header handling. |
| `SPIKO_DB_PORT` | *(Compose host port)* | `5433` | Host loopback port mapped to PostgreSQL `:5432`. |
| `SPIKO_DB_URL` | `jdbc:postgresql://localhost:5432/spiko_fin` | `jdbc:postgresql://postgres:5432/spiko_fin` | PostgreSQL JDBC URL. |
| `SPIKO_DB_USERNAME` | `spiko` | `spiko` | PostgreSQL username. |
| `SPIKO_DB_PASSWORD` | *(empty; `spiko_local_dev` in `local`)* | `${SPIKO_DB_PASSWORD:-spiko_local_dev}` | PostgreSQL password. |
| `SPIKO_DB_MAX_POOL_SIZE` | `20` | *(base default)* | HikariCP `maximum-pool-size`. |
| `SPIKO_DB_MIN_IDLE` | `5` | *(base default)* | HikariCP `minimum-idle`. |
| `SPIKO_REDIS_HOST` | `localhost` | `redis` | Redis hostname. |
| `SPIKO_REDIS_PORT` | `6379` | `6379` | Redis port. |
| `SPIKO_REDIS_PASSWORD` | *(empty)* | *(base default)* | Redis auth password (if enabled). |
| `SPIKO_JWT_ISSUER` | `spiko-fin` | *(base default)* | RS256 JWT `iss` claim & validator value. |
| `SPIKO_JWT_ACCESS_TTL` | `15m` | *(base default)* | Access token lifetime. |
| `SPIKO_JWT_REFRESH_TTL` | `7d` | *(base default)* | Refresh token lifetime. |
| `SPIKO_JWT_PUBLIC_KEY_PEM` | *(empty)* | *(base default)* | X.509 RSA public key PEM (`>= 2048`-bit, required in `prod`). |
| `SPIKO_JWT_PRIVATE_KEY_PEM` | *(empty)* | *(base default)* | PKCS#8 RSA private key PEM (paired with public key, required in `prod`). |
| `SPIKO_JWT_ALLOW_EPHEMERAL_KEYS` | `false` (`true` in `local`) | *(local profile)* | Allows in-memory RSA key generation for non-prod use only. |
| `SPIKO_RATE_LIMIT_ENABLED` | `true` | *(base default)* | Enables/disables Redis sliding-window rate limiter. |
| `SPIKO_RATE_LIMIT_WINDOW_SECONDS` | `60` | *(base default)* | Sliding-window duration in seconds. |
| `SPIKO_RATE_LIMIT_DEFAULT_MAX` | `120` | *(base default)* | Max requests/window for default routes. |
| `SPIKO_RATE_LIMIT_AUTH_MAX` | `20` | *(base default)* | Max requests/window for `/api/v1/auth/**`. |
| `SPIKO_RATE_LIMIT_ORDER_MAX` | `60` | *(base default)* | Max requests/window for `/api/v1/orders/**`. |
| `OTEL_TRACES_SAMPLER_ARG` | `0.1` (`1.0` in `local`) | *(local profile)* | Trace sampling probability (`0.0`–`1.0`). |
| `OTEL_EXPORTER_OTLP_TRACES_ENDPOINT` | `http://localhost:4318/v1/traces` | `http://otel-lgtm:4318/v1/traces` | OTLP HTTP traces endpoint. |
| `OTEL_EXPORTER_OTLP_LOGS_ENDPOINT` | `http://localhost:4318/v1/logs` | `http://otel-lgtm:4318/v1/logs` | OTLP HTTP logs endpoint. |
| `OTEL_EXPORTER_OTLP_METRICS_ENDPOINT` | `http://localhost:4318/v1/metrics` | `http://otel-lgtm:4318/v1/metrics` | OTLP HTTP metrics endpoint. |
| `GRAFANA_ADMIN_USER` | *(Compose)* | `admin` | Grafana admin username. |
| `GRAFANA_ADMIN_PASSWORD` | *(Compose)* | `admin` | Grafana admin password. |

---

## Local Service Endpoints

All Docker Compose ports bind strictly to loopback (`127.0.0.1`).

| Service | Local URL / Port | Notes |
| :--- | :--- | :--- |
| **`spiko-fin` API** | `http://127.0.0.1:8080` | Base REST API (`/api/v1/**`). |
| **Swagger UI** | `http://127.0.0.1:8080/swagger-ui.html` | Interactive OpenAPI 3.1 UI (disabled in `prod`). Spec at `/v3/api-docs`. |
| **Actuator Health & Probes** | `http://127.0.0.1:8080/actuator/health` | Public probes at `/actuator/health/liveness` and `/actuator/health/readiness`. (`info` & `metrics` exposed but require auth.) |
| **Grafana UI** | `http://127.0.0.1:3000` | Anonymous Admin enabled locally (`admin` / `admin`). Pre-provisioned `spiko-fin-overview` 16-panel dashboard. |
| **OTLP Collector (gRPC / HTTP)** | `127.0.0.1:4317` / `127.0.0.1:4318` | Receivers inside `spiko-fin-otel-lgtm`. |
| **PostgreSQL 17** | `127.0.0.1:5433` | Host port mapped to container `:5432` (db `spiko_fin`, user `spiko`). |
| **Redis 7** | `127.0.0.1:6379` | Append-only persistence enabled. |
| **postgres-exporter** | `http://127.0.0.1:9187/metrics` | Prometheus PostgreSQL metrics exporter. |
| **cAdvisor** | `http://127.0.0.1:8081` | Container CPU / RAM metrics exporter. |

---

## End-to-End `curl` Cookbook

Every endpoint returns the standard `ApiResponse<T>` envelope:

```json
{
  "success": true,
  "data": {},
  "error": null,
  "meta": {
    "timestamp": "2027-01-01T00:00:00Z",
    "requestId": "...",
    "traceId": "...",
    "pagination": null
  }
}
```

All `BigDecimal` values are serialized as **plain decimal strings** (e.g. `"1000.0000"`, `"1.99501246"`). Examples below use Bash syntax (`curl` + `jq`); on Windows PowerShell, use `curl.exe` with escaped quotes or Git Bash / WSL.

```bash
BASE_URL="http://127.0.0.1:8080"
```

### 1. Register Investor (`POST /api/v1/auth/register` → `201 Created`)

Atomically creates a `ROLE_INVESTOR` user and provisions a `0.0000 USD` `USER_CASH` wallet.

```bash
curl -sS -X POST "${BASE_URL}/api/v1/auth/register" \
  -H "Content-Type: application/json" \
  -d '{
    "email": "investor@example.com",
    "password": "StrongPassword!123",
    "fullName": "Jane Investor"
  }' | jq .
```

### 2. Login (`POST /api/v1/auth/login` → `200 OK`)

```bash
LOGIN_JSON=$(curl -sS -X POST "${BASE_URL}/api/v1/auth/login" \
  -H "Content-Type: application/json" \
  -d '{
    "email": "investor@example.com",
    "password": "StrongPassword!123"
  }')

ACCESS_TOKEN=$(echo "$LOGIN_JSON" | jq -r '.data.tokens.accessToken')
REFRESH_TOKEN=$(echo "$LOGIN_JSON" | jq -r '.data.tokens.refreshToken')
```

### 3. Deposit + Idempotency Replay (`POST /api/v1/accounts/deposit` → `200 OK`)

`Idempotency-Key` is **required** (`1..64` chars). Repeating the exact same key and payload returns the cached receipt with HTTP header `Idempotency-Replayed: true` and `"replayed": true`.

```bash
DEP_KEY="dep-$(uuidgen)"

# First execution -> fresh ledger transaction (replayed: false)
curl -i -sS -X POST "${BASE_URL}/api/v1/accounts/deposit" \
  -H "Authorization: Bearer ${ACCESS_TOKEN}" \
  -H "Idempotency-Key: ${DEP_KEY}" \
  -H "Content-Type: application/json" \
  -d '{
    "amount": "1000.0000",
    "currency": "USD",
    "description": "Initial wire funding"
  }'

# Exact replay -> response includes header "Idempotency-Replayed: true" and data.replayed == true
curl -i -sS -X POST "${BASE_URL}/api/v1/accounts/deposit" \
  -H "Authorization: Bearer ${ACCESS_TOKEN}" \
  -H "Idempotency-Key: ${DEP_KEY}" \
  -H "Content-Type: application/json" \
  -d '{
    "amount": "1000.0000",
    "currency": "USD",
    "description": "Initial wire funding"
  }'
```

### 4. List Seeded Investment Products (`GET /api/v1/products` → `200 OK`)

Flyway `V4` seeds 5 active `USD` products (`SPIKO-MMF-USD`, `SPIKO-BND-USD`, `SPIKO-MF-USD`, `SPIKO-EQ-USD`, `SPIKO-GLD-USD`).

```bash
PRODUCTS_JSON=$(curl -sS "${BASE_URL}/api/v1/products?status=ACTIVE&page=0&size=20" \
  -H "Authorization: Bearer ${ACCESS_TOKEN}")

echo "$PRODUCTS_JSON" | jq '.data.items[] | {id, code, productType, currentNav, feeBps, minInvestmentAmount, version}'

# Pick the seeded Money Market Fund (00000000-0000-7000-8000-000000000101)
PRODUCT_ID="00000000-0000-7000-8000-000000000101"
```

### 5. Buy Product (`POST /api/v1/orders/buy` → `201 Created`)

```bash
BUY_JSON=$(curl -sS -X POST "${BASE_URL}/api/v1/orders/buy" \
  -H "Authorization: Bearer ${ACCESS_TOKEN}" \
  -H "Idempotency-Key: buy-$(uuidgen)" \
  -H "Content-Type: application/json" \
  -d "{
    \"productId\": \"${PRODUCT_ID}\",
    \"amount\": \"200.0000\",
    \"currency\": \"USD\"
  }")

echo "$BUY_JSON" | jq .
BOUGHT_UNITS=$(echo "$BUY_JSON" | jq -r '.data.units')
```

> **Note**: `amount` is the **gross** investment amount; `netAmount = grossAmount + feeAmount` is debited from the investor's cash wallet. Buy units are truncated `DOWN` to scale `8`.

### 6. View Portfolio (`GET /api/v1/portfolio` → `200 OK`)

```bash
curl -sS "${BASE_URL}/api/v1/portfolio?currency=USD" \
  -H "Authorization: Bearer ${ACCESS_TOKEN}" | jq .

# Single holding lookup (retains realizedPnl even after closing to 0 units)
curl -sS "${BASE_URL}/api/v1/portfolio/holdings/${PRODUCT_ID}" \
  -H "Authorization: Bearer ${ACCESS_TOKEN}" | jq .
```

### 7. Sell Units (`POST /api/v1/orders/sell` → `201 Created`)

```bash
# Partial or full sell (here selling exact bought units to close position)
curl -sS -X POST "${BASE_URL}/api/v1/orders/sell" \
  -H "Authorization: Bearer ${ACCESS_TOKEN}" \
  -H "Idempotency-Key: sell-$(uuidgen)" \
  -H "Content-Type: application/json" \
  -d "{
    \"productId\": \"${PRODUCT_ID}\",
    \"units\": \"${BOUGHT_UNITS}\"
  }" | jq .
```

> **Note**: Response includes `realizedPnl` (`netProceeds - costBasisRemoved`).

### 8. Withdraw Cash (`POST /api/v1/accounts/withdraw` → `200 OK`)

```bash
curl -sS -X POST "${BASE_URL}/api/v1/accounts/withdraw" \
  -H "Authorization: Bearer ${ACCESS_TOKEN}" \
  -H "Idempotency-Key: wdr-$(uuidgen)" \
  -H "Content-Type: application/json" \
  -d '{
    "amount": "100.0000",
    "currency": "USD",
    "description": "Cash redemption payout"
  }' | jq .
```

### 9. Inspect Ledger History (`GET /api/v1/ledger/me` → `200 OK`)

```bash
curl -sS "${BASE_URL}/api/v1/ledger/me?currency=USD&page=0&size=20" \
  -H "Authorization: Bearer ${ACCESS_TOKEN}" | jq .
```

*(Paginated order history is also available at `GET /api/v1/orders?page=0&size=20` and `GET /api/v1/orders/{orderId}`.)*

### 10. Admin NAV Update & Ledger Reconciliation (`ADMIN` / `AUDITOR`)

There is no public admin self-registration endpoint; promote a user role to `ADMIN` (or `AUDITOR` for reconciliation only) in PostgreSQL for local testing, then login to obtain `ADMIN_TOKEN`.

```bash
# Get current version of the product
PROD_VERSION=$(curl -sS "${BASE_URL}/api/v1/products/${PRODUCT_ID}" \
  -H "Authorization: Bearer ${ADMIN_TOKEN}" | jq -r '.data.version')

# Update NAV price with optimistic locking (ROLE_ADMIN)
curl -sS -X PATCH "${BASE_URL}/api/v1/admin/products/${PRODUCT_ID}/price" \
  -H "Authorization: Bearer ${ADMIN_TOKEN}" \
  -H "Content-Type: application/json" \
  -d "{
    \"navPrice\": \"101.50000000\",
    \"expectedVersion\": ${PROD_VERSION}
  }" | jq .

# Run full double-entry reconciliation (ROLE_ADMIN or ROLE_AUDITOR)
curl -sS "${BASE_URL}/api/v1/admin/ledger/reconcile" \
  -H "Authorization: Bearer ${ADMIN_TOKEN}" | jq .
```

### 11. Logout (`POST /api/v1/auth/logout` → `200 OK`)

Denylists the current access token `jti` in Redis and revokes the refresh session.

```bash
curl -sS -X POST "${BASE_URL}/api/v1/auth/logout" \
  -H "Authorization: Bearer ${ACCESS_TOKEN}" \
  -H "Content-Type: application/json" \
  -d "{
    \"refreshToken\": \"${REFRESH_TOKEN}\"
  }" | jq .
```

---

## Quality Gates & Testing

`spiko-fin` uses a 4-tier verification pipeline enforced locally and in GitHub Actions CI ([`.github/workflows/ci.yml`](.github/workflows/ci.yml)):

```powershell
# Tier 1 — Fast Inner Loop (no Docker required: Ktlint + Unit + ArchUnit)
.\gradlew.bat ktlintCheck test --tests "com.spiko.fin.unit.*" --tests "com.spiko.fin.ArchitectureRulesTest"

# Tier 2 — Full Verification Gate (Ktlint, Detekt, ArchUnit, Unit, Slice, Testcontainers, JaCoCo >= 90%, bootJar)
.\gradlew.bat clean check jacocoTestReport jacocoTestCoverageVerification bootJar

# Tier 3 — Stage A Pre-PR Auto-Review Gate (git hygiene, secret/anti-pattern scan, JDK 21 auto-detect, Tier 2)
.\scripts\pre-pr-review.ps1
```

On Linux / macOS (same command run by CI):

```bash
./gradlew check jacocoTestReport jacocoTestCoverageVerification bootJar --no-daemon
```

> **Note**: Testcontainers integration tests spawn ephemeral PostgreSQL 17 and Redis 7 containers on dynamic ports, completely isolated from the local Compose stack.

---

## Documentation Index

- [ARCHITECTURE_PLAN.md](docs/ARCHITECTURE_PLAN.md) — Approved architecture, technology rationale, module skeleton, and fintech standards
- [DEVELOPMENT_WORKFLOW.md](docs/DEVELOPMENT_WORKFLOW.md) — Git worktree lifecycle, 4-tier quality gates, and PR review workflow
- [CHECKPOINTS.md](docs/CHECKPOINTS.md) — Verified phase checkpoints (Phases 1–7) and rollback tags
- [HEXAGONAL_ARCHITECTURE_GUIDE.md](docs/HEXAGONAL_ARCHITECTURE_GUIDE.md) — Ports & adapters guide and dependency rules
- [PHASE4_AUTH_DOCUMENTATION.md](docs/PHASE4_AUTH_DOCUMENTATION.md) — Auth, RS256 JWT, Argon2id, refresh rotation, and Redis JTI denylist
- [PHASE5_LEDGER_ACCOUNT_DOCUMENTATION.md](docs/PHASE5_LEDGER_ACCOUNT_DOCUMENTATION.md) — Double-entry ledger, immutability triggers, cash wallet, and canonical locking
- [PHASE6_PRODUCT_DOCUMENTATION.md](docs/PHASE6_PRODUCT_DOCUMENTATION.md) — Product catalog, NAV history, optimistic locking, and Redis O(1) epoch cache
- [PHASE7_TRADING_PORTFOLIO_DOCUMENTATION.md](docs/PHASE7_TRADING_PORTFOLIO_DOCUMENTATION.md) — Trading engine, 3-leg/2-leg postings, cost basis, P&L math, and rounding guarantees
- [PHASE8_RELEASE_AUDIT.md](docs/PHASE8_RELEASE_AUDIT.md) — Phase 8 full-repository 4-pillar release audit and hardening summary
