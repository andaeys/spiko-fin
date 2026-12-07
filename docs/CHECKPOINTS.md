# `spiko-fin` Phase Checkpoints

This file records verified phase checkpoints on branch `main` so you can audit progress, restore any verified baseline cleanly, or resume work before starting the next phase.

---

## Checkpoint 3 — Phase 3: Database Schema (`V1`–`V6`), Immutability Triggers, Idempotency & Outbox
- **Git Tag**: `phase-3-checkpoint` *(to be tagged on `main` immediately after the workflow foundation PR merges)*
- **Baseline Commit**: `d9c8874`
- **Date**: `2026-12-07`

### Implemented Capabilities
- **Flyway SQL Migrations (`src/main/resources/db/migration/`)**:
  - `V1__create_auth_tables.sql`: `users`, `refresh_tokens` + indexes.
  - `V2__create_cash_accounts_and_ledger.sql`: `cash_accounts` (`USD` default, `CHECK (balance >= 0)` for `USER_CASH`), `ledger_transactions`, `ledger_entries`, and seeded system accounts (`SYSTEM_CASH_CLEARING`, `SYSTEM_INVESTMENT_POOL`, `SYSTEM_FEE_REVENUE`).
  - `V3__create_ledger_immutability_triggers.sql`: `prevent_ledger_mutation()` PostgreSQL `BEFORE UPDATE OR DELETE` trigger enforcing append-only accounting tables.
  - `V4__create_investment_products_and_prices.sql`: `investment_products`, `product_price_history`, and initial seeded `USD` products across all 5 product types.
  - `V5__create_orders_and_portfolio_holdings.sql`: `investment_orders`, `portfolio_holdings` (`CHECK (units >= 0)`).
  - `V6__create_idempotency_and_outbox_tables.sql`: `idempotency_keys` (unique `(user_id, idempotency_key)`), `outbox_events`.
- **Transactional Primitives (`com.spiko.fin.shared.{idempotency,outbox}`)**:
  - `IdempotencyKeyEntity`, `IdempotencyRepository` (`INSERT ... ON CONFLICT DO NOTHING`), `IdempotencyService` (replay + payload SHA-256 mismatch `422`).
  - `OutboxEventEntity`, `OutboxEventRepository`, `OutboxEventPublisher`.
- **Tests**:
  - Unit: `IdempotencyServiceTest`, `OutboxEventPublisherTest`.
  - Testcontainers Integration: `LedgerImmutabilityTest`, `IdempotencyDuplicateTest`.
- **Workflow & Governance Foundation**:
  - [DEVELOPMENT_WORKFLOW.md](./DEVELOPMENT_WORKFLOW.md), `scripts/pre-pr-review.ps1`, `.github/workflows/ci.yml`, `.github/pull_request_template.md`, `.gitattributes`, and cross-module ArchUnit boundary enforcement.

---

## Checkpoint 2 — Phase 2: Shared Kernel, Error Contract, Rate Limiting & Telemetry
- **Git Tag**: `phase-2-checkpoint` (built on `f9c6081` / `phase-2-shared-kernel`)
- **Date**: `2026-11-27`

### Implemented Capabilities
- **Domain Kernel & Centralized Rounding (`com.spiko.fin.shared.domain`)**:
  - `FinancialRounding` (`RoundingPolicy`): Centralized Banker's Rounding (`HALF_EVEN` scale 4 money/fees/percentages, scale 8 NAV/units, `DOWN` truncated buy units, `DECIMAL128` intermediates), enforced via ArchUnit.
  - `Money` (default currency `USD`, strict 3-letter ISO-4217 validation, scale 4) and `Quantity` (fractional shares scale 8).
  - `@JvmInline value class` identifiers (`UserId`, `AccountId`, `ProductId`, `OrderId`, `LedgerTransactionId`, `HoldingId`) backed by time-ordered `UuidV7`.
  - Exhaustive `ErrorCode` catalog and sealed `DomainException` hierarchy; `ClockProvider` / `SystemClockProvider`.
- **Standardized HTTP Contract & Filter Chain (`com.spiko.fin.shared.web`)**:
  - `ApiResponse<T>` + `PageResponse<T>` JSON envelope (`success`, `data`, `error`, `meta` with `requestId` & `traceId`).
  - `ApiErrorResponseWriter`, `CorrelationIdFilter`, `RateLimitingFilter` + `RedisSlidingWindowRateLimiter` (atomic Redis Lua script), `RestAuthenticationEntryPoint`, `RestAccessDeniedHandler`, and `GlobalExceptionHandler`.
- **Security Hygiene & Telemetry (`com.spiko.fin.shared.{idempotency,observability,config}`)**:
  - `RequestHasher` canonical SHA-256 JSON hashing.
  - `SensitiveDataMasker` PII/token/password redaction, `AuditLogger`, `FintechMetrics`.
  - `JacksonConfig` (plain-string `BigDecimal`), `RedisConfig` (`RedisCacheManager` + Lua script), `OpenApiConfig` (`bearerAuth` + `Idempotency-Key`), `ObservabilityConfig` (`@Observed`), `RateLimitProperties`.
- **App & Database Monitoring (`docker-compose.yml` + Grafana + Prometheus)**:
  - `prometheuscommunity/postgres-exporter:v0.16.0` on `127.0.0.1:9187`
  - `gcr.io/cadvisor/cadvisor:v0.55.1` on `127.0.0.1:8081`
  - Custom `docker/prometheus/prometheus.yaml` scrape targets inside `spiko-fin-otel-lgtm`
  - 8-panel Grafana dashboard (`docker/grafana/dashboards/spiko-fin-overview.json`) covering HTTP RPS/Latency, JVM CPU/RAM, Container CPU/RAM (`app`, `postgres`, `redis`), and PostgreSQL connection/cache/deadlock/rollback health.

### Verification Snapshot
- **Build & Automated Gates (`./gradlew clean check bootJar`)**: Passed (Ktlint, Detekt, ArchUnit, JUnit 5, Testcontainers, JaCoCo >= 90%).
- **Tests**: `60/60` passed (`0` failed, `0` skipped) — ArchUnit (`4`), Unit (`43`), WebMvc Slice (`9`), Testcontainers Integration (`4`).
- **JaCoCo Line Coverage**:
  - `shared/domain`: `98.6%` (`341/346`)
  - `shared/idempotency`: `100.0%` (`30/30`)
  - `shared/observability`: `94.4%` (`101/107`)
  - `shared/config`: `92.6%` (`100/108`)
  - `shared/web`: `85.0%` (`255/300`)
- **Live Services**:
  - `spiko-fin-app`: `http://127.0.0.1:8080/actuator/health` -> `200`, `/swagger-ui/index.html` -> `200`, unauthenticated `/api/v1/does-not-exist` -> `401` JSON `ApiResponse`
  - `spiko-fin-otel-lgtm`: `http://127.0.0.1:3000/api/health` -> `200` (Prometheus scraping `postgres-exporter` & `cadvisor` live)
  - `spiko-fin-postgres`, `spiko-fin-redis`, `spiko-fin-postgres-exporter`, `spiko-fin-cadvisor`: running & healthy

### Restore / Rollback Commands
```bash
# Checkout Phase 2 checkpoint (read-only inspect or branch from tag)
git checkout phase-2-checkpoint

# Or reset a feature branch back to Phase 2 cleanly
git reset --hard phase-2-checkpoint
```

---

## Checkpoint 1 — Phase 1: Project Bootstrap & Local Docker Infrastructure
- **Git Tag**: `phase-1-bootstrap` (`2192279`)
- **Scope**: Gradle Kotlin DSL + version catalog, Spring Boot `4.1.3` / Kotlin `2.3.21` / Java `21`, Ktlint, Detekt, JaCoCo, ArchUnit, Testcontainers (`BaseIntegrationTest`), fail-closed `BootstrapSecurityConfig`, PostgreSQL 17, Redis 7, Grafana LGTM, and Dockerfile.

---

## Next Up — Phase 4 (`feat/phase-4-auth`)
- Follow [DEVELOPMENT_WORKFLOW.md](./DEVELOPMENT_WORKFLOW.md) to branch a fresh worktree `feat/phase-4-auth` from `main` after the workflow foundation PR is approved & merged on GitHub.
- Implement RS256 JWT authentication, Argon2id password hashing, rotating refresh tokens with reuse/theft detection, Redis JTI logout denylist, RBAC `SecurityConfig`, and the `CashAccountProvisioningPort` seam for Phase 5.
