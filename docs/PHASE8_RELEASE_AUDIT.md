# Phase 8 — Full-Repository Release Audit & `v1.0.0` Readiness

- **Branch**: `chore/phase-8-release-hardening`
- **Baseline**: `0e91789` (merged Phase 7 PR #6)
- **Date**: `2027-01-01`
- **Release Target**: `v1.0.0` *(pending final user approval; `build.gradle.kts` remains `0.1.0-SNAPSHOT` and `OpenApiConfig.kt` remains API `"v1"` until release tagging)*

---

## 1. Executive Summary & Readiness Verdict

**Verdict: READY for Stage B PR Review & `v1.0.0` Release Candidate Tagging**

- **0 CRITICAL** vulnerabilities found in the full-repository 4-pillar audit.
- **2 HIGH** and **7 MEDIUM** findings triaged: **all actionable code, security, schema, performance, and observability findings resolved** in Phase 8; `docker-compose.yml` explicitly scoped as local-dev only (all ports bound to `127.0.0.1`).
- **Automated Quality Gates (Stage A)**: `.\gradlew.bat clean check jacocoTestReport jacocoTestCoverageVerification bootJar` passed — Ktlint `0`, Detekt `0`, ArchUnit `6/6`, **295/295** tests (`0` failed, `0` skipped) across `52` suites, **96.1%** overall JaCoCo line coverage (`4949/5149`).
- **Multi-Stage Docker & Live Observability Smoke Test**: Hardened `spiko-fin:local` image (`eclipse-temurin:21-jre-alpine`, `412 MB`, non-root `spiko:spiko`, read-only `root:spiko 0440` JAR) passed live health, Swagger/OpenAPI, RBAC, full trading cookbook, Redis user-keyed rate limiting, Grafana 16-panel provisioning, and live Prometheus metric-name verification (catching and fixing `jvm_threads_live` / `jvm_threads_daemon` in Panel 12).

---

## 2. 4-Pillar Release Audit Findings Log & Resolution Status

All findings originate from the read-only baseline (`0e91789`) 4-pillar audit across Security, Concurrency/Atomicity, DB Integrity/Performance, and Clean Code/Observability.

| # | Severity | Pillar | Finding | Resolution Status |
|---|---|---|---|---|
| 1 | **HIGH** | Security / Rate Limiting | `RateLimitingFilter` had `@Order(HIGHEST_PRECEDENCE + 20)`, running before Spring Security's `FilterChainProxy` so Bearer JWT requests always fell back to `ip:$remoteAddr`. | **FIXED (`fc09d4d`)** — Removed `@Order`, disabled Servlet auto-registration via `FilterRegistrationBean(isEnabled = false)`, registered inside `SecurityConfig` after `BearerTokenAuthenticationFilter` / before `AuthorizationFilter`, checked `SecurityContextHolder` (ignoring `AnonymousAuthenticationToken`). Live-verified Redis keys `spiko:ratelimit:orders:user:<sub-uuid>`. |
| 2 | **HIGH** | Security / Rate Limiting | `path.startsWith("/api/v1/orders/")` missed exact `GET /api/v1/orders` (putting it in `default` 120/m instead of `orders` 60/m); raw `request.requestURI` risked duplicate-slash / matrix-param (`;x=1`) bypass. | **FIXED (`fc09d4d`)** — Added `normalizePath()` (strips context path, query/fragment, matrix params `;...`, collapses duplicate/trailing slashes) and exact/prefix matching for `/api/v1/auth` and `/api/v1/orders`. Live-verified `GET /api/v1/orders` emits `X-RateLimit-Limit: 60`. |
| 3 | **MEDIUM** | Security / Observability | `/actuator/info` and `/actuator/metrics` fell through to `.anyRequest().authenticated()`, exposing JVM/business metrics to `INVESTOR`. | **FIXED (`fc09d4d`)** — Added `.requestMatchers("/actuator/info", "/actuator/metrics", "/actuator/metrics/**").hasRole(ROLE_ADMIN)` in `SecurityConfig`. Live-verified `INVESTOR -> 403`, `ADMIN -> 200`. |
| 4 | **MEDIUM** | Security / Product Catalog | `GET /api/v1/products?status=SUSPENDED` allowed non-admin callers to list suspended offerings. | **FIXED (`fc09d4d`)** — Restricted non-`ACTIVE` status filters on `ProductController.listProducts` to callers with `ROLE_ADMIN` (`403 FORBIDDEN` for non-admins); preserved existing `ADMIN` contract covered by `ProductCatalogIntegrationTest` and `ProductControllerWebMvcTest`. Live-verified `INVESTOR -> 403`. |
| 5 | **MEDIUM** | Security / Local Dev Compose | `docker-compose.yml` has no Redis `--requirepass`, uses `grafana/otel-lgtm:latest` with anonymous Admin, privileged `cadvisor`, and `local` profile fallback password. | **ACCEPTED / DOCUMENTED (Local-Dev Only)** — All ports are strictly bound to `127.0.0.1`. `docker-compose.yml` is strictly for local developer workflows, not production deployment. Production deployments must supply external managed Postgres/Redis with TLS + auth, pinned container digests, `SPRING_PROFILES_ACTIVE=prod`, and `allow-ephemeral-key-generation: false`. |
| 6 | **MEDIUM** | DB Integrity / Schema | `V5` lacked CHECK constraints & `ledger_tx_id` index on `investment_orders`, and lacked `currency` column & zero-unit consistency CHECK on `portfolio_holdings`. | **FIXED (`a206103`)** — Added Flyway `V7__harden_orders_and_portfolio_constraints.sql`, wired `portfolio_holdings.currency` through `PortfolioHoldingJpaEntity`, `PortfolioHoldingJpaRepository`, and `HoldingPersistenceAdapter`, and verified all constraints via `FullSystemStressIntegrationTest` Scenario 2. |
| 7 | **MEDIUM** | Performance | `OutboxEventEntity` and `IdempotencyKeyEntity` did not extend `PersistableUuidEntity`, causing redundant `SELECT` before `INSERT` on `outbox_events`. | **FIXED (`fc09d4d`)** — `OutboxEventEntity` now extends `PersistableUuidEntity(id = id)` so `save()` issues a pure `INSERT`. `IdempotencyKeyEntity` intentionally left unchanged because new rows are inserted via native `INSERT ... ON CONFLICT DO NOTHING` (`IdempotencyRepository.tryClaim`), never via `save()`. |
| 8 | **MEDIUM** | Error Handling | `DataIntegrityViolationException` mapped all DB constraint failures to HTTP `409 RESOURCE_ALREADY_EXISTS`, masking CHECK/FK/NOT NULL defects. | **FIXED (`fc09d4d`)** — `GlobalExceptionHandler.findSqlState()` walks the `Throwable` chain using JDK `java.sql.SQLException` (zero driver leak): `23514` (CHECK), `23502` (NOT NULL), and `23503` (FK) log `ERROR` + record span error and return safe `500 INTERNAL_SERVER_ERROR` without SQL/constraint leakage; `23505` (unique) and unspecified cases return `409 RESOURCE_ALREADY_EXISTS`. |
| 9 | **MEDIUM** | Transactions | `OutboxEventPublisher.publish()` omitted explicit `rollbackFor = [Throwable::class]`. | **FIXED (`fc09d4d`)** — Updated to `@Transactional(propagation = Propagation.MANDATORY, rollbackFor = [Throwable::class])`. |
| 10 | **LOW** | Security / Logging | `CashAccountService` did not strip control characters from `idempotencyKey` in audit `referenceId`. | **FIXED (`fc09d4d`)** — Extracted `AuditLogger.sanitizeReferenceId()` (strips `[\r\n\t\p{Cntrl}]`, caps length at 64) and reused it in both `CashAccountService` and `OrderExecutionService`. |
| 11 | **LOW** | Security / Container | `Dockerfile` granted `spiko` write ownership of `/app/spiko-fin.jar`. | **FIXED (`fc09d4d`)** — Changed to `chown root:spiko /app /app/spiko-fin.jar && chmod 0750 /app && chmod 0440 /app/spiko-fin.jar`. Verified inside image: `-r--r----- 1 root spiko /app/spiko-fin.jar`. |
| 12 | **LOW** | Duplication | `RefreshTokenPersistenceAdapter` duplicated `SET LOCAL lock_timeout = '5000ms'`. | **FIXED (`fc09d4d`)** — Replaced with `PostgresLockTimeout.apply(entityManager)`. |
| 13 | **LOW** | Performance / Indexes | Composite DESC indexes lack `id DESC` tiebreaker (`ledger_entries`, `product_price_history`). | **DEFERRED (Low Impact)** — Same-timestamp rows are rare; can be added if query plans show sort overhead at scale. |
| 14 | **LOW** | Performance / Redis | `AuthService.logout` performs Redis `denylist()` inside the DB `@Transactional` block. | **ACCEPTED** — Preserves atomic failure semantics on revocation; Redis command timeout is bounded. |
| 15 | **LOW** | Config / Docs | Minor Swagger redirect (`/swagger-ui.html` -> `/swagger-ui/index.html`), `RefreshTokenJpaEntity.isNew`, `patch-index.sh` local dev script. | **ACCEPTED** — Verified live `302` redirect works; `application-prod.yml` cleanly disables both `api-docs` and `swagger-ui`. |
| 16 | **LOW** | Dead Code / Test Gaps | Unused helper hooks (`markFailed`, `markPublished`, `suspend`, `activate`); missing Phase 8 stress & filter tests. | **PARTIAL (Tests Added)** — Added unit, slice, and integration tests covering `RateLimitingFilter` user-keying/normalization, `/actuator/{info,metrics}` RBAC, `ProductController` non-`ACTIVE` rejection, SQLState mapping, `FullSystemStressIntegrationTest`, and V7 constraint probes. Utility entity/domain hooks retained for future relay/admin use. |

---

## 3. Complete REST API RBAC & Rate-Limiting Verification Table

| Method | Path | Allowed Roles | BOLA Check (`@CurrentUser` JWT `sub`) | Idempotency-Key | Rate Limit Bucket & Key |
|---|---|---|---|---|---|
| `POST` | `/api/v1/auth/register` | `permitAll` | N/A (creates `INVESTOR`) | No | `auth` (20/m, forced `ip:*`; local fallback on Redis outage) |
| `POST` | `/api/v1/auth/login` | `permitAll` | N/A (Argon2id + dummy hash) | No | `auth` (20/m, forced `ip:*`; local fallback on Redis outage) |
| `POST` | `/api/v1/auth/refresh` | `permitAll` | Token family theft detection | No | `auth` (20/m, forced `ip:*`; local fallback on Redis outage) |
| `POST` | `/api/v1/auth/logout` | Any authenticated | Ownership check on optional `refreshToken` | No | `auth` (20/m, `user:<sub>`; local fallback on Redis outage) |
| `GET` | `/api/v1/auth/me` | Any authenticated | Strict JWT `sub` | No | `auth` (20/m, `user:<sub>`; local fallback on Redis outage) |
| `GET` | `/api/v1/accounts/me` | `INVESTOR` | Strict JWT `sub` | No | `default` (120/m, `user:<sub>`) |
| `POST` | `/api/v1/accounts/deposit` | `INVESTOR` | Strict JWT `sub` | **Required** | `default` (120/m, `user:<sub>`) |
| `POST` | `/api/v1/accounts/withdraw` | `INVESTOR` | Strict JWT `sub` | **Required** | `default` (120/m, `user:<sub>`) |
| `GET` | `/api/v1/ledger/me` | `INVESTOR` | Strict JWT `sub` | No | `default` (120/m, `user:<sub>`) |
| `GET` | `/api/v1/admin/ledger/reconcile` | `ADMIN`, `AUDITOR` | N/A (system-wide read) | No | `default` (120/m, `user:<sub>`) |
| `GET` | `/api/v1/products` | Any authenticated (`?status!=ACTIVE` is `ADMIN`-only) | N/A (catalog) | No | `default` (120/m, `user:<sub>`) |
| `GET` | `/api/v1/products/{id}` | Any authenticated | N/A (catalog) | No | `default` (120/m, `user:<sub>`) |
| `GET` | `/api/v1/products/{id}/prices` | Any authenticated | N/A (catalog) | No | `default` (120/m, `user:<sub>`) |
| `GET` | `/api/v1/admin/products` | `ADMIN` | N/A (admin read) | No | `default` (120/m, `user:<sub>`) |
| `POST` | `/api/v1/admin/products` | `ADMIN` | Actor from JWT `sub` | Optional | `default` (120/m, `user:<sub>`) |
| `PATCH` | `/api/v1/admin/products/{id}/price` | `ADMIN` | Actor from JWT `sub`; `@Version` | No (optimistic lock) | `default` (120/m, `user:<sub>`) |
| `PATCH` | `/api/v1/admin/products/{id}/status` | `ADMIN` | Actor from JWT `sub`; `@Version` | No (optimistic lock) | `default` (120/m, `user:<sub>`) |
| `POST` | `/api/v1/orders/buy` | `INVESTOR` | Strict JWT `sub` | **Required** | `orders` (60/m, `user:<sub>`) |
| `POST` | `/api/v1/orders/sell` | `INVESTOR` | Strict JWT `sub` | **Required** | `orders` (60/m, `user:<sub>`) |
| `GET` | `/api/v1/orders` | `INVESTOR` | Strict JWT `sub` | No | `orders` (60/m, `user:<sub>`) |
| `GET` | `/api/v1/orders/{orderId}` | `INVESTOR` | `findByIdAndUserId(id, sub)` | No | `orders` (60/m, `user:<sub>`) |
| `GET` | `/api/v1/portfolio` | `INVESTOR` | Strict JWT `sub` | No | `default` (120/m, `user:<sub>`) |
| `GET` | `/api/v1/portfolio/holdings/{productId}` | `INVESTOR` | `findByUserIdAndProductId(sub, pid)` | No | `default` (120/m, `user:<sub>`) |
| `GET` | `/actuator/health`, `/actuator/health/**` | `permitAll` | N/A (`show-details: never` in prod) | No | Exempt |
| `GET` | `/actuator/info`, `/actuator/metrics`, `/actuator/metrics/**` | `ADMIN` | N/A | No | `default` (120/m, `user:<sub>`) |
| `GET` | `/v3/api-docs/**`, `/swagger-ui/**`, `/swagger-ui.html` | `permitAll` (disabled in prod) | N/A | No | Exempt |

---

## 4. Concurrency, Atomicity & V7 DB Hardening Summary

- **Lock Ordering**: Strict `cash_accounts` (ascending unsigned 128-bit UUID order via `CanonicalLockOrder`) -> `portfolio_holdings` (`INSERT ... ON CONFLICT DO NOTHING` + `FOR UPDATE`), guarded by `PostgresLockTimeout` (`SET LOCAL lock_timeout = '5000ms'`).
- **Authoritative Pricing**: `OrderExecutionService` bypasses the Redis product cache via `getProductsByIds()`.
- **Flyway `V7__harden_orders_and_portfolio_constraints.sql`**:
  - `investment_orders`: `chk_investment_orders_status`, `chk_investment_orders_currency` (`^[A-Z]{3}$`), `chk_investment_orders_net_amount` (`BUY: gross + fee`, `SELL: gross - fee`), `chk_investment_orders_executed_ledger_tx` (`status <> 'EXECUTED' OR ledger_tx_id IS NOT NULL`), and partial index `idx_investment_orders_ledger_tx_id`.
  - `portfolio_holdings`: added `currency VARCHAR(3) NOT NULL DEFAULT 'USD'` (backfilled from `investment_products`), `chk_portfolio_holdings_currency`, and `chk_portfolio_holdings_zero_unit_consistency` (`units > 0 OR (avg_cost_basis = 0 AND total_cost_basis = 0)`).
- **Partial-Sell Rounding Drift**: Documented in [PHASE7_TRADING_PORTFOLIO_DOCUMENTATION.md](./PHASE7_TRADING_PORTFOLIO_DOCUMENTATION.md) (subsection 4.1) — partial sells round released cost basis with `HALF_EVEN` (at most `0.0001` USD drift per partial sell), while full sells zero exact residual `totalCostBasis` and `avgCostBasis`.

---

## 5. Stress Test & Live Docker / Observability Evidence

### 5.1 `FullSystemStressIntegrationTest` (Testcontainers PostgreSQL 17 + Redis 7)
- **Scenario 1 (40 concurrent ops)**: 4 investors executing mixed deposit, withdraw, fee-bearing buy/sell, zero-fee buy/sell, idempotent replay, portfolio, and ledger reads + 4 concurrent admin NAV updates -> **0** HTTP 5xx, expected `200`/`201` + `1x 200 / 1x 409` optimistic lock contests, **0** PostgreSQL deadlocks (`pg_stat_database.deadlocks` delta == `0`), exact wallet == ledger entry sum equality, holding invariants & ISO currency checks, `reconcile().balanced == true`, and exact `FintechMetrics` counter deltas.
- **Scenario 2 (V7 constraint probes)**: Direct rolled-back SQL probes verified PostgreSQL rejects every violated `chk_investment_orders_*` and `chk_portfolio_holdings_*` constraint by exact name, and confirmed `idx_investment_orders_ledger_tx_id` exists in `pg_indexes`.

### 5.2 Multi-Stage Docker Build (`spiko-fin:local`)
- **Builder**: `eclipse-temurin:21-jdk-alpine` (dependency warm cache + `./gradlew bootJar -x test -x ktlintCheck -x detekt --no-daemon`).
- **Runtime**: `eclipse-temurin:21-jre-alpine`, `curl` installed, non-root `spiko:spiko` (`1001:1001`), `drwxr-x--- root:spiko /app`, `-r--r----- root:spiko /app/spiko-fin.jar`.
- **Image**: `sha256:030d17788d038f137cabe026270d96ac53824b91d7ba2401ac63a94515b989fc`, size `412,014,841` bytes (`~412 MB`), `HEALTHCHECK` on `/actuator/health`, `ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/spiko-fin.jar"]`.

### 5.3 Isolated Live Full-Stack Smoke Test (`p8smoke` — cleaned up post-run)
- **Health & Docs**: `/actuator/health` `200`, `/actuator/health/liveness` `200`, `/actuator/health/readiness` `200`, `/v3/api-docs` `200`, `/swagger-ui.html` `302 -> /swagger-ui/index.html`, `/swagger-ui/index.html` `200`.
- **RBAC**: `INVESTOR` -> `403` on `/actuator/metrics`, `/actuator/info`, and `/api/v1/products?status=SUSPENDED`; `ADMIN` -> `200` on `/actuator/metrics`, `/actuator/info`, and `/api/v1/admin/ledger/reconcile` (`balanced=true`).
- **Cookbook Flow**: `register` (`201`) -> `login` (`200`) -> `deposit` (`200`) + duplicate replay (`200`, `Idempotency-Replayed: true`) -> `products` (`200`) -> `buy` (`201`, `X-RateLimit-Limit: 60`) -> `GET /api/v1/orders` (`200`, `X-RateLimit-Limit: 60`) -> `portfolio` (`200`) -> `sell` (`201`) -> `withdraw` (`200`) -> `ledger/me` (`200`, `4` entries) -> `logout` (`200`).
- **Redis Keys Verified**: `spiko:ratelimit:default:user:<uuid>`, `spiko:ratelimit:orders:user:<uuid>`, `spiko:ratelimit:auth:ip:<ip>`.
- **Grafana & Prometheus Live Verification**:
  - `GET http://127.0.0.1:3000/api/dashboards/uid/spiko-fin-overview` -> `200`, `5` rows, `16` data panels (`version: 3` in JSON).
  - Queried `http://127.0.0.1:9090/api/v1/label/__name__/values` inside `otel-lgtm` (781 total metric names): caught and fixed Panel 12 mismatch (`jvm_threads_live_threads` -> `jvm_threads_live`, `jvm_threads_daemon_threads` -> `jvm_threads_daemon`).
  - Live series confirmed: `spiko_orders_total` (`BUY BOND: 1`, `SELL BOND: 1`), `spiko_order_volume_usd_total` (`BUY BOND: 1000`, `SELL BOND: 500`), `jvm_threads_live` (`43`), `hikaricp_connections_idle` (`5`).
  - 25/29 PromQL metrics present live; remaining 4 are `container_*` (`cadvisor`, skipped in isolated smoke test without privileged mounts) and lazily registered `spiko_lock_contention_total` / `spiko_rate_limit_exceeded_total` (verified exact names in `FintechMetrics.kt`).

---

## 6. Test Suite Inventory & JaCoCo Line Coverage (Stage A)

- **Command**: `.\gradlew.bat clean check jacocoTestReport jacocoTestCoverageVerification bootJar --no-daemon` (`BUILD SUCCESSFUL in 4m 44s`)
- **Total Tests**: **295/295** passed (`0` failed, `0` errors, `0` skipped) across **52** suites:
  - ArchUnit (`ArchitectureRulesTest`): `6` (1 suite)
  - Unit Tests: `188` (30 suites)
  - WebMvc Slice Tests: `62` (9 suites)
  - Testcontainers Integration Tests: `39` (12 suites, including `FullSystemStressIntegrationTest`: `2`)
- **Overall JaCoCo Line Coverage**: **96.1%** (`4949/5149`)

| Package | Line Coverage | Covered / Total |
|---|---|---|
| `account/domain` | `100.0%` | `54/54` |
| `account/application/service` | `98.5%` | `328/333` |
| `account/adapter/in/web` | `97.6%` | `82/84` |
| `account/adapter/out/persistence` | `94.9%` | `75/79` |
| `account/application/port/in` | `90.5%` | `57/63` |
| `auth/domain` | `100.0%` | `94/94` |
| `auth/adapter/out/redis` | `100.0%` | `15/15` |
| `auth/application/service` | `99.0%` | `201/203` |
| `auth/adapter/out/persistence` | `94.0%` | `94/100` |
| `auth/application/port/in` | `90.3%` | `28/31` |
| `auth/adapter/in/web` | `89.7%` | `105/117` |
| `ledger/domain` | `100.0%` | `134/134` |
| `ledger/application/service` | `100.0%` | `68/68` |
| `ledger/application/port/in` | `100.0%` | `19/19` |
| `ledger/adapter/in/web` | `100.0%` | `102/102` |
| `ledger/adapter/out/persistence` | `73.5%` | `122/166` |
| `order/adapter/out/persistence` | `100.0%` | `76/76` |
| `order/application/port/out` | `100.0%` | `8/8` |
| `order/application/service` | `99.4%` | `343/345` |
| `order/application/port/in` | `97.5%` | `39/40` |
| `order/domain` | `97.1%` | `100/103` |
| `order/adapter/in/web` | `96.7%` | `147/152` |
| `portfolio/adapter/in/web` | `100.0%` | `79/79` |
| `portfolio/domain` | `99.5%` | `206/207` |
| `portfolio/application/service` | `98.0%` | `50/51` |
| `portfolio/adapter/out/persistence` | `93.3%` | `70/75` |
| `portfolio/application/port/in` | `76.9%` | `10/13` |
| `product/domain` | `100.0%` | `149/149` |
| `product/application/service` | `100.0%` | `242/242` |
| `product/application/port/in` | `100.0%` | `51/51` |
| `product/adapter/out/redis` | `99.0%` | `198/200` |
| `product/adapter/out/persistence` | `93.9%` | `124/132` |
| `product/adapter/in/web` | `93.8%` | `181/193` |
| `shared/domain` | `99.2%` | `376/379` |
| `shared/observability` | `98.4%` | `121/123` |
| `shared/config` | `95.3%` | `261/274` |
| `shared/persistence` | `94.1%` | `16/17` |
| `shared/outbox` | `91.7%` | `44/48` |
| `shared/web` | `91.1%` | `326/358` |
| `shared/idempotency` | `90.5%` | `153/169` |
| **Overall** | **96.1%** | **4949/5149** |
