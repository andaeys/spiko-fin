# `spiko-fin` Phase Checkpoints

This file records verified phase checkpoints on branch `main` so you can audit progress, restore any verified baseline cleanly, or resume work before starting the next phase.

---

## Checkpoint 8 — Phase 8: Full-System Stress Verification, Grafana Dashboard & Release Hardening
- **Git Tag**: `v1.0.0` *(pending final PR approval, merge, and version bump from `0.1.0-SNAPSHOT`)*
- **Branch**: `chore/phase-8-release-hardening`
- **Date**: `2027-01-01`

### Implemented Capabilities
- **Database Hardening (`V7` + Portfolio Persistence)**:
  - `V7__harden_orders_and_portfolio_constraints.sql`: `chk_investment_orders_status`, `chk_investment_orders_currency`, `chk_investment_orders_net_amount`, `chk_investment_orders_executed_ledger_tx`, partial index `idx_investment_orders_ledger_tx_id`, `portfolio_holdings.currency` (`VARCHAR(3) NOT NULL DEFAULT 'USD'`, backfilled from `investment_products`), `chk_portfolio_holdings_currency`, and `chk_portfolio_holdings_zero_unit_consistency`.
  - Wired `currency` column through `PortfolioHoldingJpaEntity`, `PortfolioHoldingJpaRepository.insertEmptyIfAbsent`, and `HoldingPersistenceAdapter`.
- **Full-Repository 4-Pillar Audit Hardening (`fc09d4d`)**:
  - `RateLimitingFilter` + `SecurityConfig`: moved rate limiter inside Spring Security after Bearer JWT authentication (`FilterRegistrationBean(isEnabled = false)`), verified `user:<sub-uuid>` keying (ignoring `AnonymousAuthenticationToken`), normalized paths (collapsing duplicate slashes & stripping matrix params `;...`), and fixed exact `/api/v1/orders` & `/api/v1/auth` bucket matching.
  - Restricted `/actuator/info`, `/actuator/metrics`, `/actuator/metrics/**` to `ROLE_ADMIN` and non-`ACTIVE` `GET /api/v1/products?status=...` filters to `ROLE_ADMIN` (preserving existing admin contracts).
  - `OutboxEventEntity` extends `PersistableUuidEntity`; `OutboxEventPublisher.publish()` adds `rollbackFor = [Throwable::class]`.
  - `GlobalExceptionHandler` inspects JDK `SQLException.sqlState` (`23514`/`23502`/`23503` -> logged `ERROR` + safe `500`, `23505` -> `409`).
  - Shared `AuditLogger.sanitizeReferenceId()` reused by `CashAccountService` and `OrderExecutionService`; `RefreshTokenPersistenceAdapter` reuses `PostgresLockTimeout.apply()`; `Dockerfile` hardens JAR permissions to `root:spiko 0440`.
- **Multi-Stage Docker, 16-Panel Grafana Dashboard & Documentation**:
  - Multi-stage Alpine `Dockerfile` (`eclipse-temurin:21-jdk-alpine` -> `21-jre-alpine`, `412 MB`, non-root `spiko:spiko`, read-only JAR) & deny-list `.dockerignore`.
  - 5-row, 16-data-panel `docker/grafana/dashboards/spiko-fin-overview.json` (`version: 3`), live-verified against Prometheus in `otel-lgtm` (fixed Panel 12 `jvm_threads_live` / `jvm_threads_daemon`).
  - Added `README.md` (architecture, quickstart, env matrix, curl cookbook), Phase 7 subsection 4.1 (partial-sell rounding drift), and `docs/PHASE8_RELEASE_AUDIT.md`.
- **Full-System Stress Testing (`FullSystemStressIntegrationTest`)**:
  - 40 concurrent mixed investor + admin ops against Testcontainers PG 17 + Redis 7 (`0` 5xx, `0` PG deadlocks, wallet == ledger sums, holding invariants, `reconcile().balanced == true`, exact `FintechMetrics` deltas) plus rolled-back V7 CHECK constraint probes.

### Verification Snapshot
- **Build & Automated Gates (`.\gradlew.bat clean check jacocoTestReport jacocoTestCoverageVerification bootJar`)**: Passed (Ktlint `0`, Detekt `0`, ArchUnit `6/6`, JUnit 5, Testcontainers, JaCoCo `>= 90%`, `bootJar`).
- **Tests**: `295/295` passed (`0` failed, `0` skipped) across `52` suites — ArchUnit (`6`), Unit (`188`), WebMvc Slice (`62`), Testcontainers Integration (`39`).
- **JaCoCo Line Coverage**: Overall `96.1%` (`4949/5149`) — see [PHASE8_RELEASE_AUDIT.md](./PHASE8_RELEASE_AUDIT.md) for the full package breakdown.
- **Live Docker / Grafana / Prometheus Smoke Test**: Passed (`spiko-fin:local` `412 MB`, health/liveness/readiness/Swagger/RBAC/cookbook/idempotency/Redis `user:*` keys, Grafana `16` data panels, `25/29` live PromQL metrics verified).

### Documentation
- [PHASE8_RELEASE_AUDIT.md](./PHASE8_RELEASE_AUDIT.md) — 4-pillar audit log, resolution statuses, updated RBAC & rate-limit matrix, V7 hardening, stress/Docker/Grafana/Prometheus evidence, and Stage A JaCoCo table.
- [README.md](../README.md) — release quickstart, architecture diagram, profile/env matrix, and complete curl cookbook.

---

## Checkpoint 7 — Phase 7: Trading Engine (`order`) & Portfolio Analytics (`portfolio`)
- **Git Tag**: `phase-7-trading-portfolio` *(to be tagged on `main` after PR approval & merge)*
- **Branch**: `feat/phase-7-trading-portfolio`
- **Date**: `2027-01-01`

### Implemented Capabilities
- **Additive Cash Settlement Seam (`com.spiko.fin.account`)**:
  - `TradeCashSettlementPort` (`account.application.port.in`) & `CashTradeSettlementService` (`account.application.service`, `Propagation.MANDATORY`): scalar ID resolution, canonical ascending `FOR UPDATE` locking (`cash_accounts`), domain `debit`/`credit` invariants (`ACCOUNT_FROZEN`, `INSUFFICIENT_FUNDS`), 3-leg (`fee > 0`) and 2-leg (`fee == 0`) settlement returning exact `balanceAfter` snapshots without modifying `CashAccountService`.
- **Portfolio Analytics & Cost Basis (`com.spiko.fin.portfolio`)**:
  - `domain`: pure Kotlin `PortfolioHolding` (All-In Net weighted-average cost basis, partial sell preserving `avgCostBasis`, full sell zeroing cost residual and retaining `realizedPnl`, `InsufficientHoldingsException`) and `PortfolioSummary` / `HoldingValuation` / `AssetAllocation` (mark-to-market valuation, net worth, unrealized/realized P&L including closed positions, asset allocation % by `ProductType`).
  - `application`: `GetPortfolioUseCase` (batched `getProductsByIds` — zero N+1), `UpdateHoldingPort` (`applyBuy`/`applySell`, `Propagation.MANDATORY`), `PortfolioService`.
  - `adapter`: `PortfolioHoldingJpaEntity` (`@Version`, `PersistableUuidEntity`), `HoldingPersistenceAdapter` (race-safe native `INSERT ... ON CONFLICT DO NOTHING` + `SELECT ... FOR UPDATE` with `PostgresLockTimeout`), and `PortfolioController` (`GET /api/v1/portfolio`, `GET /api/v1/portfolio/holdings/{productId}`).
- **Trading Engine (`com.spiko.fin.order`)**:
  - `domain`: pure Kotlin `OrderSide`, `OrderStatus`, `OrderQuote` (net equation & currency invariants), `PricingCalculator` (`HALF_EVEN` fee bps, `DOWN`-truncated buy units, dust/100%-fee guards), and `InvestmentOrder`.
  - `application`: `BuyProductUseCase`, `SellProductUseCase`, `GetOrdersUseCase`, `OrderExecutionService` (idempotency claim -> product guards -> Lock Step 1 `cash_accounts` -> Lock Step 2 `portfolio_holdings` -> 3-leg/2-leg balanced ledger posting -> immutable order save -> outbox `BuyOrderExecuted`/`SellOrderExecuted` -> audit & `FintechMetrics.recordOrder`), and `OrderQueryService` (batched `getProductsByIds`, owner-scoped BOLA protection).
  - `adapter`: `InvestmentOrderJpaEntity` (immutable `updatable = false`), `OrderPersistenceAdapter`, and `OrderController` (`POST /api/v1/orders/buy`, `POST /api/v1/orders/sell`, `GET /api/v1/orders`, `GET /api/v1/orders/{orderId}`).
- **Zero-Touch Guarantees**: Zero production changes to `auth/**`, `product/**`, `SecurityConfig.kt`, `RateLimitingFilter.kt`, `FintechMetrics.kt`, `ErrorCode.kt`, or `DomainException.kt`.

### Verification Snapshot
- **Build & Automated Gates (`.\scripts\pre-pr-review.ps1` / `./gradlew clean check jacocoTestReport jacocoTestCoverageVerification bootJar`)**: Passed (Ktlint `0`, Detekt `0`, ArchUnit `6/6`, JUnit 5, Testcontainers, JaCoCo `>= 90%`, `bootJar`, Stage B 4-Pillar review: `0` Critical / `0` High / `0` blocking Medium remaining).
- **Tests**: `288/288` passed (`0` failed, `0` skipped) — ArchUnit (`6`), Unit (`187`), WebMvc Slice (`58`), Testcontainers Integration (`37`). Phase 7 added `53` tests across 11 suites.
- **JaCoCo Line Coverage**:
  - `order/domain`: `97.1%` (`100/103`)
  - `order/application/service`: `99.1%` (`347/350`)
  - `order/adapter/out/persistence`: `100.0%` (`76/76`)
  - `order/adapter/in/web`: `96.7%` (`147/152`)
  - `portfolio/domain`: `99.5%` (`206/207`)
  - `portfolio/application/service`: `98.0%` (`50/51`)
  - `portfolio/adapter/out/persistence`: `93.0%` (`66/71`)
  - `portfolio/adapter/in/web`: `100.0%` (`79/79`)
  - `account/application/service`: `98.5%` (`328/333`)
  - `account/adapter/out/persistence`: `94.9%` (`75/79`)
  - Overall Total: `96.0%` (`4895/5097`)

### Documentation
- [PHASE7_TRADING_PORTFOLIO_DOCUMENTATION.md](./PHASE7_TRADING_PORTFOLIO_DOCUMENTATION.md) — hexagonal architecture, 3-leg/2-leg accounting, canonical lock ordering & first-buy race diagram, cost-basis & P&L math, REST API & RBAC matrix, and observability signals.

---

## Checkpoint 6 — Phase 6: Multi-Product Investment Catalog (`product`)
- **Git Tag**: `phase-6-product` *(to be tagged on `main` after PR approval & merge)*
- **Branch**: `feat/phase-6-product`
- **Date**: `2026-12-31`

### Implemented Capabilities
- **Pure Domain Model (`com.spiko.fin.product.domain`)**:
  - `ProductType` (`MUTUAL_FUND`, `BOND`, `EQUITY`, `MONEY_MARKET`, `GOLD`), `ProductStatus` (`ACTIVE`, `SUSPENDED`), append-only `ProductPricePoint` (`validateAndRoundNavPrice` via `FinancialRounding.roundPrice`, scale `8`, `HALF_EVEN`, rejecting sub-half-unit dust that rounds to `0`), and `InvestmentProduct` (`code` normalization, ISO-4217 currency matching, `feeBps` `0..10_000`, `updateNav`, `suspend`/`activate`/`transitionStatus`, and Phase 7 guards `requireTradable` `422 PRODUCT_NOT_TRADABLE` and `requireMinimumInvestment` `422 CURRENCY_MISMATCH` / `422 BELOW_MINIMUM_AMOUNT`).
- **Application Services & Phase 7 Seam (`com.spiko.fin.product.application`)**:
  - `ListProductsUseCase`, `GetProductUseCase` (including batch seam `getProductsByIds` for zero-N+1 portfolio valuation), and `ManageProductUseCase` implemented by `ProductService`, depending strictly on `ProductRepositoryPort`, `ProductCachePort`, and shared kernel ports.
  - Two-layer optimistic locking (`expectedVersion` pre-check + JPA `@Version` `409 CONCURRENT_MODIFICATION`), optional `Idempotency-Key` creation (`IdempotencyService` replay with flat receipt DTO), transactional `OutboxEventPublisher` (`ProductCreated`, `ProductNavUpdated`, `ProductStatusUpdated`), structured `AuditLogger` events, and `@Observed` Micrometer spans.
- **Persistence Adapter (`com.spiko.fin.product.adapter.out.persistence`)**:
  - `InvestmentProductJpaEntity` extending `PersistableUuidEntity` (`@Version`, immutable `code`/`currency`) and append-only `ProductPriceHistoryJpaEntity`, backed by Flyway `V4` (`investment_products`, `product_price_history`, composite descending index `idx_product_price_history_product_effective`).
  - `ProductPersistenceAdapter` using `saveAndFlush` before inserting price history / outbox rows (FK safety under `hibernate.order_inserts: true`, mapping unique `code` conflicts to `409 RESOURCE_ALREADY_EXISTS`), `findAllByIdIn` for batch lookup, and `findFiltered` for paginated filtering ordered by `code ASC`.
- **Redis O(1) Epoch Cache Adapter (`com.spiko.fin.product.adapter.out.redis`)**:
  - `RedisProductCacheAdapter` implementing zero-`KEYS`/`SCAN` O(1) invalidation via direct `DEL` (item key, `60s` TTL) and `INCR` epoch rotation (catalog `60s` TTL, price history `30s` TTL).
  - Pre-read epoch capture (`captureCatalogEpoch()` / `capturePriceHistoryEpoch(productId)`) passed unchanged to both `get*` and `put*` to prevent stale-fill races; `afterCommit()` deferral via `TransactionSynchronizationManager` so rollbacks never evict and readers never cache uncommitted data.
  - Flat Jackson 3 DTOs with fail-open decoding inside `readCached` covering `DataAccessException`, `JacksonException`, `IllegalArgumentException`, and `DomainException` (degrading cleanly to PostgreSQL 17 with zero HTTP `500` errors).
- **REST API & RBAC (`com.spiko.fin.product.adapter.in.web`)**:
  - 7 routes across `ProductController` (`GET /api/v1/products`, `GET /api/v1/products/{id}`, `GET /api/v1/products/{id}/prices` for any authenticated role) and `AdminProductController` (`GET /api/v1/admin/products`, `POST /api/v1/admin/products`, `PATCH /api/v1/admin/products/{id}/price`, `PATCH /api/v1/admin/products/{id}/status` restricted to `ADMIN`), with defense-in-depth `@PreAuthorize`, `@Valid` DTO bounds, plain-string `BigDecimal` serialization, and unified `PageResponse` pagination metadata in both `data.pagination` and `meta.pagination`.
  - Updated `AuthFlowIntegrationTest` to assert `200 OK` (replacing pre-Phase 6 `404 NOT_FOUND`) on `GET /api/v1/admin/products` for `ADMIN`.

### Verification Snapshot
- **Build & Automated Gates (`.\scripts\pre-pr-review.ps1` / `./gradlew clean check jacocoTestReport jacocoTestCoverageVerification bootJar`)**: Passed (Ktlint `0`, Detekt `0`, ArchUnit `6/6`, JUnit 5, Testcontainers, JaCoCo `>= 90%`, `bootJar`, Stage B 4-Pillar review: `0` Critical / `0` High / `0` Medium).
- **Tests**: `235/235` passed (`0` failed, `0` skipped) — ArchUnit (`6`), Unit (`148`), WebMvc Slice (`49`), Testcontainers Integration (`32`). Phase 6 suites (`57`): `InvestmentProductDomainTest` (`8`), `ProductServiceTest` (`14`), `RedisProductCacheAdapterTest` (`10`), `ProductControllerWebMvcTest` (`7`), `AdminProductControllerWebMvcTest` (`11`), `ProductCatalogIntegrationTest` (`7`).
- **JaCoCo Line Coverage**:
  - `product/domain`: `100.0%` (`149/149`)
  - `product/application/port/in`: `100.0%` (`51/51`)
  - `product/application/service`: `100.0%` (`242/242`)
  - `product/adapter/in/web`: `94.2%` (`178/189`)
  - `product/adapter/out/persistence`: `93.9%` (`124/132`)
  - `product/adapter/out/redis`: `99.0%` (`198/200`)
  - Overall Total: `95.2%` (`3639/3821`)

### Documentation
- [PHASE6_PRODUCT_DOCUMENTATION.md](./PHASE6_PRODUCT_DOCUMENTATION.md) — hexagonal architecture, domain invariants, seeded `V4` catalog, Redis O(1) epoch caching & pre-read capture, optimistic locking sequences, REST API & RBAC matrix, and Phase 7 integration seam guide.

---

## Checkpoint 5 — Phase 5: Immutable Double-Entry Ledger (`ledger`) & Cash Wallet (`account`)
- **Git Tag**: `phase-5-ledger-account` *(to be tagged on `main` after PR approval & merge)*
- **Branch**: `feat/phase-5-ledger-account`
- **Date**: `2026-12-10`

### Implemented Capabilities
- **Shared Concurrency & Persistence Primitives (`com.spiko.fin.shared.{domain,persistence}`)**:
  - `CanonicalLockOrder`, `HoldingLockKey`, and `CanonicalLockedResources`: unsigned 128-bit UUID comparator (`compareUuidsUnsigned`) matching PostgreSQL `ORDER BY uuid ASC` for deadlock-free `orderAccountIds`, `orderHoldingKeys`, `lockAccountsInOrder`, and Phase 7 `lockAccountsThenHoldings`.
  - `PostgresLockTimeout`: executes `SET LOCAL lock_timeout = '5000ms'` inside pessimistic locking transactions for fail-fast `409 LOCK_CONTENTION` handling.
- **Immutable Double-Entry Ledger (`com.spiko.fin.ledger`)**:
  - `domain`: `LedgerAccountType`, `LedgerEntryType` (`DEBIT`/`CREDIT`), `LedgerReferenceType` (`DEPOSIT`/`WITHDRAW`/`BUY`/`SELL`), `LedgerEntry`, `LedgerEntryDraft`, `LedgerEntryDetail`, `LedgerTransaction` (enforcing `MIN_ENTRIES = 2`, at least one `DEBIT` and one `CREDIT`, matching currency, and `totalDebits() == totalCredits()`), and `ReconciliationReport` (`TransactionImbalance`, `AccountBalanceDiscrepancy`).
  - `application`: `PostLedgerTransactionUseCase` / `LedgerPostingService` (`Propagation.MANDATORY`), `QueryLedgerUseCase` / `LedgerQueryService` (`page >= 0`, `1 <= size <= 100`), `ReconcileLedgerUseCase` / `ReconciliationService` (dual-invariant check with `FintechMetrics.recordReconciliationFailure()` and `AuditLogger` `LEDGER_RECONCILIATION_DRIFT`).
  - `adapter`: `LedgerController` (`GET /api/v1/ledger/me` for `INVESTOR`, `GET /api/v1/admin/ledger/reconcile` for `ADMIN`/`AUDITOR`), `LedgerTransactionJpaEntity` / `LedgerEntryJpaEntity` (`updatable = false` + Flyway `V3` triggers), and `LedgerPersistenceAdapter` (`saveAndFlush` parent before entries under `hibernate.order_inserts: true`, paginated SQL join, and native reconciliation queries).
- **Cash Wallet & Cross-Module Seam (`com.spiko.fin.account`)**:
  - `domain`: `CashAccount`, `AccountStatus` (`ACTIVE`/`FROZEN`) enforcing credit-normal `credit`/`debit` invariants (`InsufficientFundsException` `422`, `AccountFrozenException` `422`).
  - `application`: `CashAccountService` implementing `CashAccountProvisioningPort` (`Propagation.MANDATORY`, replacing the Phase 4 persistence stub), `GetAccountBalanceUseCase`, `DepositUseCase`, and `WithdrawUseCase` with scalar ID resolution (Hibernate L1 cache safety), `CanonicalLockOrder` + `PESSIMISTIC_WRITE` + `@Version`, `IdempotencyService` replay (`Idempotency-Replayed: true`), balanced `LedgerPostingService` posting, and `OutboxEventPublisher` (`DepositCompleted`/`WithdrawalCompleted`).
  - `adapter`: `CashAccountController` (`GET /api/v1/accounts/me`, `POST /api/v1/accounts/deposit`, `POST /api/v1/accounts/withdraw`), `CashAccountJpaEntity` (`@Version`), `CashAccountJpaRepository` (`ORDER BY a.id ASC` `PESSIMISTIC_WRITE`), and `CashAccountPersistenceAdapter`.

### Verification Snapshot
- **Build & Automated Gates (`./gradlew clean check jacocoTestReport jacocoTestCoverageVerification bootJar`)**: Passed (Ktlint 0, Detekt 0, ArchUnit 6/6, JUnit 5, Testcontainers, JaCoCo >= 90%, bootJar).
- **Tests**: `178/178` passed (`0` failed, `0` skipped) — ArchUnit (`6`), Unit (`116`), WebMvc Slice (`31`), Testcontainers Integration (`25`).
- **JaCoCo Line Coverage**:
  - `shared/domain`: `98.9%` (`375/379`)
  - `shared/persistence`: `82.4%` (`14/17`)
  - `ledger/domain`: `100.0%` (`134/134`)
  - `ledger/application/service`: `100.0%` (`68/68`)
  - `ledger/adapter/out/persistence`: `73.5%` (`122/166`)
  - `ledger/adapter/in/web`: `100.0%` (`102/102`)
  - `account/domain`: `100.0%` (`54/54`)
  - `account/application/service`: `97.9%` (`238/243`)
  - `account/adapter/out/persistence`: `94.5%` (`69/73`)
  - `account/adapter/in/web`: `97.6%` (`82/84`)
  - Overall Total: `94.3%` (`2696/2858`)

---

## Checkpoint 4 — Phase 4: Authentication & Authorization Module (`auth`)
- **Git Tag**: `phase-4-auth` *(to be tagged on `main` after PR approval & merge)*
- **Branch**: `feat/phase-4-auth` (implemented in `implement_auth_module` worktree)
- **Date**: `2026-12-09`

### Implemented Capabilities
- **Security & RS256 Infrastructure (`com.spiko.fin.shared.{config,web}`)**:
  - `JwtProperties` & `JwtKeyConfig`: RS256 asymmetric `NimbusJwtEncoder` / `NimbusJwtDecoder` with `JwtTimestampValidator`, `JwtIssuerValidator`, and `JwtDenylistValidator` (`TokenDenylistLookup`), fail-fast PEM validation (`>= 2048`-bit RSA, ephemeral keys disallowed in `application.yml`/`prod`), and `Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8()`.
  - `SecurityConfig`: Stateless OAuth2 Resource Server + RBAC (`INVESTOR`, `ADMIN`, `AUDITOR`) replacing `BootstrapSecurityConfig`, unified `ApiResponse` 401/403 handlers on both filter-chain and resource-server paths, and `MdcUserContextFilter`.
  - `AuthenticatedUser` / `@CurrentUser` / `CurrentUserArgumentResolver` (`WebMvcConfig` + `OpenApiConfig` ignore): extracts verified `UserId` strictly from JWT `sub` for BOLA protection.
- **Cross-Phase Account Seam (`com.spiko.fin.account`)**:
  - `CashAccountProvisioningPort` (`account.application.port.in`) & `CashAccountProvisioningAdapter` (`account.adapter.out.persistence`): atomically provisions a `0.0000 USD` `USER_CASH` row in `cash_accounts` during registration.
- **`auth` Hexagonal Module (`com.spiko.fin.auth`)**:
  - `domain`: `User`, `Role`, `UserStatus`, `RefreshToken`, `AuthTokens` (pure Kotlin, zero framework dependencies).
  - `application`: `RegisterUseCase`, `LoginUseCase`, `RefreshTokenUseCase`, `LogoutUseCase`, `GetCurrentUserUseCase`, `JwtTokenProvider`, `AuthService` (timing-equalized Argon2id login, `PESSIMISTIC_WRITE` + `lock_timeout = 5000ms` refresh rotation with `TOKEN_REUSE_DETECTED` family revocation, BOLA logout guard, Redis JTI denylist).
  - `adapter`: `AuthController` (`POST /api/v1/auth/{register,login,refresh,logout}`, `GET /api/v1/auth/me`), `UserJpaEntity`/`PersistenceAdapter`, `RefreshTokenJpaEntity`/`PersistenceAdapter`, and fail-closed `RedisTokenDenylistAdapter`.

### Verification Snapshot
- **Build & Automated Gates (`./gradlew clean check jacocoTestReport jacocoTestCoverageVerification bootJar`)**: Passed (Ktlint `0`, Detekt `0`, ArchUnit, JUnit 5, Testcontainers, JaCoCo `>= 90%`, `bootJar`).
- **Tests**: `116/116` passed (`0` failed, `0` skipped) — ArchUnit (`6`), Unit (`75`), WebMvc Slice (`17`), Testcontainers Integration (`18`).
- **JaCoCo Line Coverage**:
  - `auth/domain`: `100.0%` (`94/94`)
  - `auth/application/service`: `99.0%` (`204/206`)
  - `auth/adapter/out/redis`: `100.0%` (`15/15`)
  - `account/adapter/out/persistence`: `100.0%` (`25/25`)
  - `auth/adapter/out/persistence`: `91.1%` (`102/112`)
  - `auth/adapter/in/web`: `90.0%` (`108/120`)
  - `shared/config`: `95.2%` (`256/269`)
  - `shared/domain`: `98.9%` (`344/348`)
  - `shared/web`: `90.1%` (`290/322`)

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

## Next Up — Release Candidate Review & `v1.0.0` Tagging
- Complete Stage B PR review on `chore/phase-8-release-hardening` and verify GitHub Actions CI passes.
- After final user approval, decide on bumping `build.gradle.kts` from `0.1.0-SNAPSHOT` to `1.0.0`, merge to `main`, and tag `v1.0.0`.
