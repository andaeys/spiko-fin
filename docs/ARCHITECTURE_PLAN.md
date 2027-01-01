# `spiko-fin` — Fintech Investment Backend Implementation Plan

## Goal Description

Design and build **`spiko-fin`**, a production-grade financial technology backend for a **multi-product investment platform** (supporting Mutual Funds, Bonds, Equities/ETFs, Money Market, and Gold/Commodities).

The platform supports:
- **User Authentication & Role-Based Access Control (RBAC)** with self-contained **RS256 JWT** access tokens, rotating refresh tokens, and reuse detection.
- **Cash Funding**: Atomic **Deposit** and **Withdraw** operations.
- **Investment Product Catalog**: Multi-product management with versioned NAV/unit pricing and price history.
- **Trading Execution**: Atomic **Buy** and **Sell** orders with fee calculation, weighted-average cost basis, and realized P&L tracking.
- **Portfolio Analytics**: Real-time holdings, cost basis, market valuation, unrealized/realized P&L, and asset allocation breakdown.
- **Immutable Double-Entry Ledger Audit Trail**: Append-only accounting journal enforced in both domain logic and PostgreSQL triggers, guaranteeing every cent balances (`SUM(debits) == SUM(credits)`).

All features are engineered around **SOLID**, **ACID**, **race-condition safety**, **strict atomicity ("1 fail, all fail")**, **duplicate-transaction prevention (idempotency)**, **structured logging**, **OpenTelemetry distributed tracing**, **Grafana LGTM monitoring**, and **horizontal scalability**.

---

## High-Level System Architecture

```mermaid
flowchart TB
    Client["Web / Mobile Client"]

    subgraph Edge["HTTP Edge & Security Layer"]
        RateLimit["Redis Rate Limiter Filter"]
        Correlation["Correlation & MDC Filter (requestId / traceId)"]
        Security["Spring Security 7 (RS256 JWT + RBAC)"]
    end

    subgraph App["spiko-fin — Spring Boot 4.1.3 / Kotlin 2.3 / Java 21 Virtual Threads"]
        subgraph Modules["Modular Monolith (Hexagonal Architecture)"]
            AuthMod["auth module"]
            AccountMod["account module (Deposit / Withdraw)"]
            ProductMod["product module (Catalog / NAV Prices)"]
            OrderMod["order module (Buy / Sell Engine)"]
            PortfolioMod["portfolio module (Holdings & P&L)"]
            LedgerMod["ledger module (Immutable Double-Entry)"]
        end
        Shared["shared kernel (Money, Quantity, ApiResponse, Idempotency)"]
    end

    subgraph Data["Local Docker Data Infrastructure"]
        PG[("PostgreSQL 17 (ACID Source of Truth)")]
        Redis[("Redis 7 (Rate Limit, Token Denylist, Price Cache)")]
    end

    subgraph Obs["Observability — grafana/otel-lgtm (100% Free & Open Source)"]
        OTel["OTel Collector (OTLP 4317/4318)"]
        Tempo["Grafana Tempo (Traces)"]
        Prom["Prometheus / Mimir (Metrics)"]
        Loki["Grafana Loki (Structured Logs)"]
        Grafana["Grafana UI (:3000)"]
    end

    Client --> RateLimit --> Correlation --> Security --> Modules
    Modules --> Shared
    Modules --> PG
    Modules --> Redis
    RateLimit --> Redis
    App -- "OTLP Traces, Metrics, Logs" --> OTel
    OTel --> Tempo
    OTel --> Prom
    OTel --> Loki
    Tempo --> Grafana
    Prom --> Grafana
    Loki --> Grafana
```

---

## Technology Stack & Rationale

| Category | Technology Choice | Why This Choice |
| :--- | :--- | :--- |
| **Language** | **Kotlin 2.3.21** | Concise, null-safe (`-Xjsr305=strict`), `sealed interface` error modeling, inline `value class` domain IDs, managed by Spring Boot 4.1.3 BOM. |
| **JVM Runtime** | **Java 21 LTS** | LTS stability + **Virtual Threads** (`spring.threads.virtual.enabled=true`) for massive I/O scalability with simple synchronous JDBC code. |
| **Framework** | **Spring Boot 4.1.3** | Active production-stable release (Spring Boot 3.5 reached OSS EOL on June 30, 2026). Includes official `spring-boot-starter-opentelemetry`, Jackson 3 (`tools.jackson`), lazy datasource connections, and Spring Security 7.1. |
| **Build Tool** | **Gradle (Kotlin DSL)** | Wrapper pinned to Gradle 8.14+ / 9.x (`build.gradle.kts`, `gradle/libs.versions.toml` version catalog). Native Kotlin ergonomics. |
| **Database** | **PostgreSQL 17** (Docker) | Battle-tested ACID RDBMS with `SELECT ... FOR UPDATE`, partial/unique indexes, `NUMERIC(19,8)` exact decimals, and immutability triggers. |
| **Migrations** | **Flyway** (`spring-boot-starter-flyway`) | Deterministic, versioned SQL migrations (`V1__...sql`). Hibernate set to `ddl-auto: validate` so schema drift fails fast. |
| **Cache & Edge** | **Redis 7** (Docker) | Atomic Lua sliding-window rate limiting, revoked access-token JTI denylist, and short-TTL read cache for product catalog/prices. |
| **Auth & Crypto** | **Spring Security 7 + Nimbus RS256 + Argon2id** | Built-in `spring-boot-starter-security-oauth2-resource-server` (`NimbusJwtEncoder` / `NimbusJwtDecoder`). Zero third-party JWT library lag; RS256 asymmetric signing prepares for future microservices; Argon2id is OWASP #1 for password hashing. |
| **Tracing (Free)** | **OpenTelemetry + Grafana Tempo** | Official `spring-boot-starter-opentelemetry` (Micrometer Observation API + OTel bridge + OTLP) + `datasource-micrometer` for SQL query spans. Vendor-neutral CNCF standard. |
| **Monitoring (Free)** | **Grafana LGTM** (`grafana/otel-lgtm`) | Single free open-source Docker container bundling **Loki** (logs) + **Grafana** (dashboards) + **Tempo** (traces) + **Prometheus/Mimir** (metrics) with pre-wired `traceId` correlation. |
| **Logging** | **SLF4J + Logback + Spring Structured JSON (ECS)** | Native Spring Boot 4 `logging.structured.format` (JSON ECS in docker/prod, readable colored output locally), Kotlin wrapper (`kotlin-logging-jvm`), automatic MDC `traceId`/`spanId`/`requestId`, and PII masking. |
| **API Docs** | **Springdoc OpenAPI 3.2.x** | Swagger UI + OpenAPI 3.1 schema compatible with Spring Boot 4.1 & Jackson 3. |
| **Testing** | **JUnit 5 + MockK + Testcontainers + ArchUnit** | Real PostgreSQL & Redis containers via `@ServiceConnection` (no H2 fakes!), concurrency stress tests, and automated hexagonal boundary tests. |
| **Code Quality** | **Ktlint + Detekt** | Enforces formatting, readability, complexity limits, and Kotlin best practices on every build. |

---

## Confirmed Decisions & Review Checkpoints

> [!IMPORTANT]
> **Locked-In Architectural & Process Standards**
> 1. **Spring Boot 4.1.3 & Jackson 3**: Spring Boot 3.5 reached OSS EOL in June 2026. Using **Spring Boot 4.1.3** provides native `spring-boot-starter-opentelemetry`, `spring.datasource.connection-fetch=lazy`, and active security support (Jackson 3 `tools.jackson.*` + modular starters).
> 2. **Decimal Precision, Currency & Centralized Rounding (Confirmed)**:
>    - All rounding across the entire codebase is centralized in **`shared/domain/FinancialRounding.kt`** (enforced by an **ArchUnit** rule banning direct `RoundingMode` / `BigDecimal.setScale(...)` calls anywhere else).
>    - Monetary amounts use `BigDecimal` stored as PostgreSQL `NUMERIC(19, 4)` rounded via `FinancialRounding` (`RoundingMode.HALF_EVEN` Banker's Rounding).
>    - Investment product units/shares & NAV prices use `NUMERIC(19, 8)` to support fractional units; intermediate division uses `MathContext.DECIMAL128` to avoid double-rounding drift.
>    - **Default currency is `USD`**, and every financial table & value object explicitly carries `currency VARCHAR(3)` for seamless future multi-currency expansion.
> 3. **Double-Entry Immutability**: `ledger_transactions` and `ledger_entries` are strictly **append-only**, enforced by PostgreSQL `BEFORE UPDATE OR DELETE` triggers.
> 4. **Phase-by-Phase Execution + Full Testing + End-of-Phase Audit (Confirmed)**:
>    - Built **one phase at a time**, pausing after each phase for walkthrough and approval before starting the next.
>    - **Every phase leaves the application buildable, runnable, and testable locally** (`docker compose up -d`, `./gradlew check`, `./gradlew bootRun --args='--spring.profiles.active=local'`).
>    - **Comprehensive testing per phase** (implement clean Hexagonal code first, then write full JUnit 5 + MockK + AssertJ unit tests for all logic-based code with JaCoCo ≥ 90% coverage gate, plus slice & Testcontainers integration tests).
>    - **Mandatory 4-Pillar Audit at the end of every phase**: Security, Performance, Clean Code/SOLID, and Code Smell/Duplication.

---

## Project Directory & Code Skeleton

We use a **Modular Monolith with Hexagonal (Ports & Adapters) Architecture**. Each business module owns its own `domain`, `application`, and `adapter` packages, and only communicates across modules via well-defined **application ports** (enforced automatically by **ArchUnit**).

```text
spiko-fin/
├── build.gradle.kts                               # Gradle Kotlin DSL build, plugins, dependencies, quality gates
├── settings.gradle.kts                            # Root project name: "spiko-fin"
├── gradle/
│   └── libs.versions.toml                         # Centralized dependency version catalog
├── docker-compose.yml                             # Local stack: postgres:17, redis:7, grafana/otel-lgtm
├── Dockerfile                                     # Multi-stage Java 21 distroless/alpine runtime image
├── config/
│   └── detekt/detekt.yml                          # Static analysis & code complexity rules
├── docker/
│   ├── postgres/init.sql                          # Local DB extensions if needed
│   └── grafana/
│       └── dashboards/spiko-fin-overview.json     # Pre-provisioned RED + Fintech + JVM Grafana dashboard
├── docs/
│   └── ARCHITECTURE_PLAN.md                       # Persisted copy of this approved architecture plan
└── src/
    ├── main/
    │   ├── resources/
    │   │   ├── application.yml                    # Shared base configuration (Virtual Threads, JPA validate, OTel, JSON)
    │   │   ├── application-local.yml              # Local dev defaults (readable colored logs, 100% trace sampling)
    │   │   ├── application-prod.yml               # Production profile (ECS JSON logs, DB/Redis TLS defaults, Swagger disabled)
    │   │   ├── logback-spring.xml                 # Console + OTLP Logback appender + PII masking converter
    │   │   └── db/migration/                      # Versioned Flyway SQL migrations
    │   │       ├── V1__create_auth_tables.sql
    │   │       ├── V2__create_cash_accounts_and_ledger.sql
    │   │       ├── V3__create_ledger_immutability_triggers.sql
    │   │       ├── V4__create_investment_products_and_prices.sql
    │   │       ├── V5__create_orders_and_portfolio_holdings.sql
    │   │       └── V6__create_idempotency_and_outbox_tables.sql
    │   └── kotlin/com/spiko/fin/
    │       ├── SpikoFinApplication.kt             # @SpringBootApplication entry point
    │       │
    │       ├── shared/                            # Cross-cutting kernel (zero business-domain coupling)
    │       │   ├── domain/
    │       │   │   ├── FinancialRounding.kt       # Single centralized rounding policy (money/fee/units/NAV/%, DECIMAL128 intermediates)
    │       │   │   ├── Money.kt                   # Value object: BigDecimal(scale=4), currency, delegates rounding to FinancialRounding
    │       │   │   ├── Quantity.kt                # Value object: BigDecimal(scale=8) for fractional units, delegates to FinancialRounding
    │       │   │   ├── Identifiers.kt             # @JvmInline value classes: UserId, AccountId, ProductId, OrderId
    │       │   │   ├── ErrorCode.kt               # Exhaustive machine-readable fintech error code catalog
    │       │   │   ├── DomainException.kt         # Sealed hierarchy of domain errors (HTTP status + retryable flag)
    │       │   │   └── ClockProvider.kt           # Injectable Clock port for deterministic time testing
    │       │   ├── web/
    │       │   │   ├── ApiResponse.kt             # Standard JSON envelope (success, data, error, meta)
    │       │   │   ├── PageResponse.kt            # Standard pagination payload
    │       │   │   ├── GlobalExceptionHandler.kt  # @RestControllerAdvice: Domain, Validation, Parsing, DB, Lock, Fallback 500
    │       │   │   ├── RestAuthenticationEntryPoint.kt # Filter-chain 401 handler -> unified ApiResponse JSON
    │       │   │   ├── RestAccessDeniedHandler.kt      # Filter-chain 403 handler -> unified ApiResponse JSON
    │       │   │   ├── CorrelationIdFilter.kt     # Populates X-Request-Id, traceId, spanId, userId in MDC
    │       │   │   └── RateLimitingFilter.kt      # Redis Lua sliding-window rate limiter -> 429 ApiResponse + Retry-After
    │       │   ├── idempotency/
    │       │   │   ├── IdempotencyService.kt      # Atomic DB-backed duplicate prevention + payload SHA-256 check
    │       │   │   ├── IdempotencyKeyEntity.kt    # JPA entity for idempotency_keys
    │       │   │   ├── IdempotencyRepository.kt   # Native INSERT ... ON CONFLICT DO NOTHING & lookup
    │       │   │   └── RequestHasher.kt           # Deterministic canonical SHA-256 request payload hashing
    │       │   ├── outbox/
    │       │   │   ├── OutboxEventEntity.kt       # Transactional outbox table entity
    │       │   │   └── OutboxEventPublisher.kt    # Writes domain events in the same DB transaction
    │       │   ├── observability/
    │       │   │   ├── FintechMetrics.kt          # Micrometer business counters, timers, gauges
    │       │   │   ├── AuditLogger.kt             # Structured security & financial audit log helper
    │       │   │   └── SensitiveDataMasker.kt     # Redacts tokens, passwords, emails in logs
    │       │   └── config/
    │       │       ├── SecurityConfig.kt          # Stateless SecurityFilterChain, RS256 JwtDecoder, RBAC
    │       │       ├── JwtKeyConfig.kt            # RSA keypair loader (PEM / env / dev auto-gen) + NimbusJwtEncoder
    │       │       ├── JacksonConfig.kt           # BigDecimal string/plain serialization, ISO-8601 UTC dates
    │       │       ├── RedisConfig.kt             # RedisTemplate + CacheManager (product price cache)
    │       │       ├── OpenApiConfig.kt           # Swagger/OpenAPI Bearer JWT & Idempotency-Key header docs
    │       │       └── ObservabilityConfig.kt     # @Observed aspect + OTel resource attributes
    │       │
    │       ├── auth/                              # Module 1: Identity, Authentication & Authorization
    │       │   ├── domain/
    │       │   │   ├── User.kt                    # Aggregate: email, passwordHash, roles, status
    │       │   │   ├── Role.kt                    # Enum: INVESTOR, ADMIN, AUDITOR
    │       │   │   └── RefreshToken.kt            # Token family tracking for rotation & theft detection
    │       │   ├── application/
    │       │   │   ├── port/in/                   # RegisterUseCase, LoginUseCase, RefreshTokenUseCase, LogoutUseCase
    │       │   │   ├── port/out/                  # UserRepositoryPort, RefreshTokenPort, TokenDenylistPort
    │       │   │   └── service/
    │       │   │       ├── AuthService.kt         # Registration (auto-creates cash wallet!), login, rotation, logout
    │       │   │       └── JwtTokenProvider.kt    # Generates RS256 access tokens & opaque hashed refresh tokens
    │       │   └── adapter/
    │       │       ├── in/web/
    │       │       │   ├── AuthController.kt      # POST /api/v1/auth/{register,login,refresh,logout}
    │       │       │   └── AuthDtos.kt            # Validated request/response DTOs
    │       │       └── out/
    │       │           ├── persistence/           # UserJpaEntity, RefreshTokenJpaEntity, JPA repositories & adapter
    │       │           └── redis/                 # RedisTokenDenylistAdapter (instant JWT JTI revocation)
    │       │
    │       ├── ledger/                            # Module 2: Immutable Double-Entry Accounting Engine
    │       │   ├── domain/
    │       │   │   ├── LedgerTransaction.kt       # Header: refType, refId, description, entries (invariant: sum==0!)
    │       │   │   ├── LedgerEntry.kt             # Line: accountId, entryType (DEBIT/CREDIT), amount, balanceAfter
    │       │   │   └── LedgerAccountType.kt       # USER_CASH, SYSTEM_CASH_CLEARING, SYSTEM_FEE_REVENUE, SYSTEM_INVESTMENT_POOL
    │       │   ├── application/
    │       │   │   ├── port/in/                   # PostLedgerTransactionUseCase, QueryLedgerUseCase, ReconcileLedgerUseCase
    │       │   │   ├── port/out/                  # LedgerRepositoryPort
    │       │   │   └── service/
    │       │   │       ├── LedgerPostingService.kt # Enforces double-entry balance rule + appends immutable entries
    │       │   │       └── ReconciliationService.kt # Verifies global zero-sum & account balance == ledger sum
    │       │   └── adapter/
    │       │       ├── in/web/
    │       │       │   ├── LedgerController.kt    # GET /api/v1/ledger/me, GET /api/v1/admin/ledger/reconcile
    │       │       │   └── LedgerDtos.kt
    │       │       └── out/persistence/           # LedgerTransactionJpaEntity, LedgerEntryJpaEntity, adapter
    │       │
    │       ├── account/                           # Module 3: Investor Cash Wallet (Deposit & Withdraw)
    │       │   ├── domain/
    │       │   │   └── CashAccount.kt             # Aggregate: balance, currency, status, credit(), debit() invariants
    │       │   ├── application/
    │       │   │   ├── port/in/                   # DepositUseCase, WithdrawUseCase, GetAccountBalanceUseCase
    │       │   │   ├── port/out/                  # CashAccountRepositoryPort (with findByIdForUpdate!)
    │       │   │   └── service/
    │       │   │       └── CashAccountService.kt  # Atomic deposit/withdraw + pessimistic lock + ledger post + idempotency
    │       │   └── adapter/
    │       │       ├── in/web/
    │       │       │   ├── CashAccountController.kt # GET /api/v1/accounts/me, POST /deposit, POST /withdraw
    │       │       │   └── CashAccountDtos.kt
    │       │       └── out/persistence/           # CashAccountJpaEntity (@Version), SpringData repo (@Lock PESSIMISTIC_WRITE)
    │       │
    │       ├── product/                           # Module 4: Multi-Product Investment Catalog
    │       │   ├── domain/
    │       │   │   ├── InvestmentProduct.kt       # Aggregate: code, name, productType, navPrice, minAmount, feeBps, status
    │       │   │   ├── ProductType.kt             # Enum: MUTUAL_FUND, BOND, EQUITY, MONEY_MARKET, GOLD
    │       │   │   └── ProductPricePoint.kt       # Historical NAV snapshot for audit & analytics
    │       │   ├── application/
    │       │   │   ├── port/in/                   # ListProductsUseCase, GetProductUseCase, ManageProductUseCase
    │       │   │   ├── port/out/                  # ProductRepositoryPort, ProductCachePort
    │       │   │   └── service/
    │       │   │       └── ProductService.kt      # Catalog queries (cached) + Admin create/update NAV + history
    │       │   └── adapter/
    │       │       ├── in/web/
    │       │       │   ├── ProductController.kt   # GET /api/v1/products, GET /api/v1/products/{id}/prices
    │       │       │   ├── AdminProductController.kt # POST /api/v1/admin/products, PATCH /{id}/price
    │       │       │   └── ProductDtos.kt
    │       │       └── out/persistence/           # InvestmentProductJpaEntity (@Version), PriceHistoryJpaEntity
    │       │
    │       ├── portfolio/                         # Module 5: Investor Holdings & Portfolio Valuation
    │       │   ├── domain/
    │       │   │   ├── PortfolioHolding.kt        # Aggregate: units, avgCostBasis, realizedPnl, applyBuy(), applySell()
    │       │   │   └── PortfolioSummary.kt        # Computed valuation: cash, holdings value, unrealized/realized P&L, allocation
    │       │   ├── application/
    │       │   │   ├── port/in/                   # GetPortfolioUseCase, UpdateHoldingPort (internal module port)
    │       │   │   ├── port/out/                  # HoldingRepositoryPort (with findForUpdate!)
    │       │   │   └── service/
    │       │   │       └── PortfolioService.kt    # Real-time portfolio valuation & holding position updates
    │       │   └── adapter/
    │       │       ├── in/web/
    │       │       │   ├── PortfolioController.kt # GET /api/v1/portfolio, GET /api/v1/portfolio/holdings/{productId}
    │       │       │   └── PortfolioDtos.kt
    │       │       └── out/persistence/           # PortfolioHoldingJpaEntity (@Version)
    │       │
    │       └── order/                             # Module 6: Investment Order Execution (Buy & Sell)
    │           ├── domain/
    │           │   ├── InvestmentOrder.kt         # Aggregate: side (BUY/SELL), units, executedPrice, gross, fee, net, status
    │           │   ├── OrderSide.kt               # Enum: BUY, SELL
    │           │   └── PricingCalculator.kt       # Pure domain calculator: gross, fee (bps), net, units (HALF_EVEN)
    │           ├── application/
    │           │   ├── port/in/                   # BuyProductUseCase, SellProductUseCase, GetOrdersUseCase
    │           │   ├── port/out/                  # OrderRepositoryPort
    │           │   └── service/
    │           │       └── OrderExecutionService.kt # Orchestrates atomic Buy/Sell (lock order -> validate -> mutate -> ledger -> outbox)
    │           └── adapter/
    │               ├── in/web/
    │               │   ├── OrderController.kt     # POST /api/v1/orders/buy, POST /api/v1/orders/sell, GET /api/v1/orders
    │               │   └── OrderDtos.kt
    │               └── out/persistence/           # InvestmentOrderJpaEntity, SpringData repo & adapter
    │
    └── test/kotlin/com/spiko/fin/
        ├── ArchitectureRulesTest.kt               # ArchUnit: Hexagonal boundaries, module isolation & centralized rounding enforcement
        ├── unit/                                  # Fast pure-JVM tests (JUnit 5 + MockK + AssertJ, zero Spring context)
        │   ├── shared/
        │   │   ├── FinancialRoundingTest.kt       # Parameterized Banker's Rounding ties, DECIMAL128 intermediates, fee/unit/NAV/% rules
        │   │   ├── MoneyAndQuantityTest.kt        # Scale, currency mismatch, zero/negative guards, FinancialRounding delegation
        │   │   ├── RequestHasherTest.kt           # Deterministic canonical SHA-256 hashing across field orderings
        │   │   ├── IdempotencyServiceTest.kt      # New key, replay hit, payload hash mismatch (422), rollback behavior
        │   │   └── SensitiveDataMaskerTest.kt     # PII & secret redaction in structured logs
        │   ├── auth/
        │   │   ├── AuthServiceTest.kt             # Register + wallet provisioning, login, refresh rotation, theft-family revoke, logout
        │   │   └── JwtTokenProviderTest.kt        # RS256 claims, roles, expiry, JTI generation
        │   ├── ledger/
        │   │   ├── LedgerTransactionInvariantTest.kt # Zero-sum debit == credit, min 2 entries, positive amounts, currency match
        │   │   ├── LedgerPostingServiceTest.kt    # Double-entry posting & error paths
        │   │   └── ReconciliationServiceTest.kt   # Balanced vs. drifted ledger detection & alert metric increment
        │   ├── account/
        │   │   ├── CashAccountDomainTest.kt       # credit(), debit(), insufficient funds, frozen account, currency guard
        │   │   └── CashAccountServiceTest.kt      # Deposit/withdraw orchestration, deterministic lock order, ledger & outbox calls
        │   ├── product/
        │   │   ├── InvestmentProductDomainTest.kt # NAV > 0, minAmount, feeBps bounds, ACTIVE/SUSPENDED transitions
        │   │   └── ProductServiceTest.kt          # Catalog filtering, cache hit/evict on NAV update, price history recording
        │   ├── portfolio/
        │   │   ├── PortfolioHoldingDomainTest.kt  # Weighted-avg cost basis on multi-buys, partial/full sell realized P&L, overdraft guard
        │   │   └── PortfolioServiceTest.kt        # Market valuation, unrealized P&L %, total net worth, allocation % by ProductType
        │   └── order/
        │       ├── PricingCalculatorTest.kt       # Parameterized buy/sell gross, fee (bps), net, fractional units, rounding edge cases
        │       └── OrderExecutionServiceTest.kt   # Full buy/sell orchestration, canonical lock order, min-amount, suspended product, fee legs
        ├── integration/                           # Full Spring Boot + Testcontainers (PostgreSQL 17 + Redis 7)
        │   ├── BaseIntegrationTest.kt             # Singleton shared PostgreSQL + Redis @ServiceConnection base
        │   ├── AuthFlowIntegrationTest.kt         # Register, login, RBAC 403, refresh rotation & token-theft revoke
        │   ├── CashWalletIntegrationTest.kt       # Deposit, withdraw, insufficient funds, double-entry check
        │   ├── TradingAndPortfolioIntegrationTest.kt # End-to-end Deposit -> Buy -> Price Change -> Sell -> P&L -> Reconcile
        │   ├── ConcurrencyRaceConditionTest.kt    # 20 concurrent withdraw/buy/sell threads -> zero overdraft, exact math
        │   ├── IdempotencyDuplicateTest.kt        # Concurrent identical keys -> executed once; payload mismatch -> 422
        │   ├── AtomicityRollbackTest.kt           # Simulated mid-tx failure -> proves 100% rollback across all tables
        │   └── LedgerImmutabilityTest.kt          # Direct SQL UPDATE/DELETE on ledger_entries -> DB trigger rejects
        └── slice/
            ├── ApiContractWebMvcTest.kt           # Validates standard ApiResponse JSON & pagination format
            └── GlobalExceptionHandlerTest.kt      # Verifies every DomainException, 400/401/403/404/409/422/429/500 & zero stack leakage
```

---

## Hexagonal Architecture & SOLID Principles Mapping

```mermaid
flowchart LR
    WebIn["adapter/in/web (REST Controllers + DTOs)"] --> PortIn["application/port/in (Use Case Interfaces)"]
    PortIn -. "implemented by" .-> AppSvc["application/service (Transactional Use Cases)"]
    AppSvc --> Domain["domain (Pure Kotlin Entities, Value Objects, Rules)"]
    AppSvc --> PortOut["application/port/out (Repository / Cache Ports)"]
    JpaOut["adapter/out/persistence (JPA Entities + PostgreSQL)"] -. "implements" .-> PortOut
    RedisOut["adapter/out/redis (Redis Adapters)"] -. "implements" .-> PortOut
```

| Principle | How `spiko-fin` Enforces It |
| :--- | :--- |
| **S — Single Responsibility** | Separate use cases and services per concern (`CashAccountService` handles cash wallet, `PricingCalculator` handles pure fee/unit math, `LedgerPostingService` handles double-entry accounting, `IdempotencyService` handles deduplication). Controllers ONLY validate/map HTTP <-> Use Cases. |
| **O — Open/Closed** | New investment product types (`CRYPTO`, `REIT`), fee calculation policies, or external payment rails are added via new `ProductType` strategies / port implementations without modifying core ledger or execution logic. |
| **L — Liskov Substitution** | Every persistence/cache adapter strictly honors its port's contract (including lock semantics and nullability). In-memory fakes in unit tests and PostgreSQL adapters in integration tests are 100% interchangeable. |
| **I — Interface Segregation** | Small, cohesive input/output ports (`DepositUseCase`, `WithdrawUseCase`, `GetAccountBalanceUseCase`) instead of giant "God Services" or fat repository interfaces. |
| **D — Dependency Inversion** | `domain` and `application` depend ONLY on Kotlin standard library and their own port interfaces — NEVER on JPA, Hibernate, Jackson, or Redis. Adapters depend inward on ports. Verified automatically on every build via **ArchUnit**. |

---

## Database Schema & Double-Entry Accounting Model

### Entity-Relationship Diagram (PostgreSQL 17)

```mermaid
erDiagram
    users ||--o{ refresh_tokens : "owns"
    users ||--o{ cash_accounts : "owns"
    users ||--o{ investment_orders : "places"
    users ||--o{ portfolio_holdings : "holds"
    users ||--o{ idempotency_keys : "submits"

    investment_products ||--o{ product_price_history : "tracks"
    investment_products ||--o{ investment_orders : "traded_in"
    investment_products ||--o{ portfolio_holdings : "held_as"

    ledger_transactions ||--|{ ledger_entries : "contains_balanced"
    cash_accounts ||--o{ ledger_entries : "affected_by"

    users {
        uuid id PK
        varchar email UK
        varchar password_hash
        varchar full_name
        varchar role
        varchar status
        timestamptz created_at
    }

    refresh_tokens {
        uuid id PK
        uuid user_id FK
        uuid token_family_id
        varchar token_hash UK
        boolean revoked
        timestamptz expires_at
        timestamptz created_at
    }

    cash_accounts {
        uuid id PK
        uuid user_id FK "NULL for SYSTEM accounts"
        varchar account_type "USER_CASH | SYSTEM_*"
        varchar currency
        numeric balance "NUMERIC(19,4) CHECK >= 0 for USER_CASH"
        varchar status
        bigint version "Optimistic lock"
        timestamptz updated_at
    }

    investment_products {
        uuid id PK
        varchar code UK
        varchar name
        varchar product_type "MUTUAL_FUND | BOND | EQUITY | MONEY_MARKET | GOLD"
        varchar currency
        numeric current_nav "NUMERIC(19,8) CHECK > 0"
        numeric min_investment_amount "NUMERIC(19,4)"
        integer fee_bps "e.g. 25 = 0.25%"
        varchar status "ACTIVE | SUSPENDED"
        bigint version
        timestamptz updated_at
    }

    product_price_history {
        uuid id PK
        uuid product_id FK
        numeric nav_price "NUMERIC(19,8)"
        timestamptz effective_at
    }

    investment_orders {
        uuid id PK
        uuid user_id FK
        uuid product_id FK
        varchar side "BUY | SELL"
        numeric units "NUMERIC(19,8) CHECK > 0"
        numeric executed_nav "NUMERIC(19,8)"
        numeric gross_amount "NUMERIC(19,4)"
        numeric fee_amount "NUMERIC(19,4)"
        numeric net_amount "NUMERIC(19,4)"
        varchar currency
        varchar status "EXECUTED | REJECTED"
        uuid ledger_tx_id FK
        timestamptz created_at
    }

    portfolio_holdings {
        uuid id PK
        uuid user_id FK
        uuid product_id FK
        numeric units "NUMERIC(19,8) CHECK >= 0"
        numeric avg_cost_basis "NUMERIC(19,8)"
        numeric total_cost_basis "NUMERIC(19,4)"
        numeric realized_pnl "NUMERIC(19,4)"
        bigint version
        timestamptz updated_at
    }

    ledger_transactions {
        uuid id PK
        varchar reference_type "DEPOSIT | WITHDRAW | BUY | SELL"
        uuid reference_id
        varchar description
        timestamptz created_at "IMMUTABLE"
    }

    ledger_entries {
        uuid id PK
        uuid transaction_id FK
        uuid account_id FK
        varchar entry_type "DEBIT | CREDIT"
        numeric amount "NUMERIC(19,4) CHECK > 0"
        varchar currency
        numeric balance_after "NUMERIC(19,4)"
        timestamptz created_at "IMMUTABLE"
    }

    idempotency_keys {
        uuid id PK
        uuid user_id FK
        varchar idempotency_key
        varchar request_hash
        varchar status "COMPLETED | FAILED"
        integer response_status
        jsonb response_body
        timestamptz created_at
        timestamptz expires_at
    }

    outbox_events {
        uuid id PK
        varchar aggregate_type
        uuid aggregate_id
        varchar event_type
        jsonb payload
        varchar status "PENDING | PUBLISHED"
        timestamptz created_at
    }
```

### Double-Entry Accounting Rules (How Every Operation Balances to Zero)

In `spiko-fin`, we seed 3 system control accounts in Flyway (`SYSTEM_CASH_CLEARING`, `SYSTEM_INVESTMENT_POOL`, `SYSTEM_FEE_REVENUE`). Every financial mutation creates a `ledger_transaction` whose entries **must satisfy `SUM(DEBIT) == SUM(CREDIT)`** per currency:

| Operation | Example | Debit Entry | Credit Entry | Net Sum |
| :--- | :--- | :--- | :--- | :--- |
| **Deposit** | Investor deposits \$1,000.00 | `SYSTEM_CASH_CLEARING`: \$1,000.00 | `USER_CASH`: \$1,000.00 | **0.00** |
| **Withdraw** | Investor withdraws \$200.00 | `USER_CASH`: \$200.00 | `SYSTEM_CASH_CLEARING`: \$200.00 | **0.00** |
| **Buy Product** | Buy \$500.00 gross + \$1.25 fee (0.25%) = \$501.25 total | `USER_CASH`: \$501.25 | `SYSTEM_INVESTMENT_POOL`: \$500.00 + `SYSTEM_FEE_REVENUE`: \$1.25 | **0.00** |
| **Sell Product** | Sell worth \$600.00 gross − \$1.50 fee = \$598.50 net | `SYSTEM_INVESTMENT_POOL`: \$600.00 | `USER_CASH`: \$598.50 + `SYSTEM_FEE_REVENUE`: \$1.50 | **0.00** |

> [!TIP]
> **Continuous Financial Reconciliation**: At any moment, `GET /api/v1/admin/ledger/reconcile` verifies TWO mathematical invariants:
> 1. Every `ledger_transaction` has `SUM(DEBIT) == SUM(CREDIT)`.
> 2. Every `cash_accounts.balance` matches its exact cumulative sum in `ledger_entries`.
> Any discrepancy triggers an immediate `CRITICAL` alert metric!

---

## Core Fintech Engineering Guarantees

### 1. Authentication & Authorization
- **Passwords**: Hashed with **Argon2id** (`Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8()`).
- **Access Tokens**: Short-lived (15 min) **RS256** signed JWTs containing `sub` (userId), `jti` (unique token ID), `roles`, `iat`, `exp`, `iss`. Validated statelessly via Spring Security's `NimbusJwtDecoder`.
- **Refresh Token Rotation & Theft Detection**:
  - Refresh tokens are 256-bit cryptographically random opaque strings; only their **SHA-256 hash** is stored in `refresh_tokens` along with `token_family_id`.
  - Calling `/auth/refresh` revokes the old refresh token and issues a new pair in the same family.
  - **Reuse Detection**: If an already-revoked refresh token is replayed (indicating theft), `spiko-fin` immediately **revokes the entire `token_family_id`** and logs a high-severity security audit event!
- **Instant Logout**: Revokes the refresh token family in PostgreSQL AND writes the access token's `jti` to Redis with TTL = remaining token lifetime.
- **Authorization (RBAC + Ownership / BOLA Prevention)**:
  - Roles: `INVESTOR` (own wallet/orders/portfolio/ledger), `ADMIN` (manage products/NAV, view system reconciliation), `AUDITOR` (read-only system ledger & reconciliation).
  - User identity is **always extracted from the verified JWT `sub` claim** — never trusted from request body/path params for investor endpoints.

### 2. Race Condition & Deadlock Prevention
Suppose an investor with **\$1,000** sends two concurrent **\$800** withdrawal (or buy) requests at the exact same millisecond:

```mermaid
sequenceDiagram
    participant T1 as Thread 1 (Withdraw $800)
    participant T2 as Thread 2 (Withdraw $800)
    participant PG as PostgreSQL (cash_accounts)

    T1->>PG: BEGIN TX
    T2->>PG: BEGIN TX
    T1->>PG: SELECT * FROM cash_accounts WHERE id = ? FOR UPDATE
    Note over PG: Row locked exclusively by T1 (balance = $1,000)
    T2->>PG: SELECT * FROM cash_accounts WHERE id = ? FOR UPDATE
    Note over T2,PG: T2 BLOCKS waiting for T1 lock (lock_timeout = 5s)
    T1->>T1: Validate $1,000 >= $800 (OK)
    T1->>PG: UPDATE cash_accounts SET balance = $200
    T1->>PG: INSERT ledger_entries & idempotency_key
    T1->>PG: COMMIT TX (Releases lock)
    PG-->>T2: Lock acquired! Reads fresh committed balance = $200
    T2->>T2: Validate $200 >= $800 (FAIL -> InsufficientFundsException)
    T2->>PG: ROLLBACK TX
    T2-->>T2: HTTP 422 INSUFFICIENT_FUNDS
```

**4-Layer Defense Against Concurrency Bugs**:
1. **Pessimistic Row Locking (`SELECT ... FOR UPDATE`)**: Every cash or holding balance mutation acquires row locks with a bounded `lock_timeout = '5s'` so stuck locks never pile up threads.
2. **Deterministic Canonical Lock Ordering**: Whenever a transaction locks multiple rows (e.g., `USER_CASH` + `SYSTEM_INVESTMENT_POOL` + `SYSTEM_FEE_REVENUE` + `portfolio_holdings`), locks are **always acquired in fixed order**:
   - Step 1: `cash_accounts` sorted by `account_id ASC` (UUID order)
   - Step 2: `portfolio_holdings` sorted by `(user_id, product_id) ASC`
   - Because circular wait is impossible, **deadlocks are mathematically eliminated**.
3. **Optimistic Locking (`@Version`)**: Applied to `cash_accounts`, `portfolio_holdings`, and `investment_products` to protect against stale-read overwrites on non-pessimistically-locked updates (e.g., concurrent admin NAV updates).
4. **PostgreSQL `CHECK` Constraints**: `CHECK (balance >= 0)` on user cash accounts and `CHECK (units >= 0)` on holdings provide an unbreakable database-level safety net.

### 3. Strict Atomicity ("1 Fail, All Fail")
Every financial write (`Deposit`, `Withdraw`, `Buy`, `Sell`) runs inside **one single ACID database transaction**:
- Annotated with `@Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = [Throwable::class])` (explicit `Throwable::class` avoids Spring's default checked-exception rollback trap).
- Inside that single transaction:
  1. Claim idempotency key
  2. Lock account(s) & holding(s) in canonical order
  3. Validate all business invariants (active product, min amount, sufficient cash/units)
  4. Persist order (`BUY`/`SELL`)
  5. Update `cash_accounts` balance(s)
  6. Update `portfolio_holdings` (units, weighted avg cost, realized P&L)
  7. Insert balanced `ledger_transactions` + `ledger_entries`
  8. Save completed response into `idempotency_keys`
  9. Write event into `outbox_events`
- If **any single step fails** (domain error, DB constraint violation, serialization error, OOM), PostgreSQL rolls back **all 9 steps atomically** — zero partial state, zero orphan ledger rows, zero phantom balances.

### 4. Duplicate Transaction Prevention (Idempotency)
All mutating financial endpoints (`POST /accounts/deposit`, `/accounts/withdraw`, `/orders/buy`, `/orders/sell`) **require** an `Idempotency-Key` header (UUID / ULID, max 64 chars).

```mermaid
sequenceDiagram
    participant C1 as Client Request #1 (Key: K1)
    participant C2 as Retry / Double-Click #2 (Key: K1)
    participant Svc as IdempotencyService + OrderService
    participant PG as PostgreSQL (idempotency_keys UNIQUE user_id+key)

    C1->>Svc: POST /orders/buy (Key: K1, Hash: H1)
    C2->>Svc: POST /orders/buy (Key: K1, Hash: H1) [Concurrent!]
    Svc->>PG: TX1: INSERT idempotency_keys(user, K1, H1, IN_PROGRESS) ON CONFLICT DO NOTHING
    Note over PG: TX1 inserts row (1 row affected), holds unique-index lock on (user, K1)
    Svc->>PG: TX2: INSERT idempotency_keys(user, K1, H1, IN_PROGRESS) ON CONFLICT DO NOTHING
    Note over PG: TX2 BLOCKS on PostgreSQL unique-index lock until TX1 commits or rolls back
    Svc->>PG: TX1: Execute Buy + Ledger + UPDATE idempotency_keys SET status=COMPLETED, response_body=...
    Svc->>PG: TX1: COMMIT
    Svc-->>C1: 201 Created (Order Result)
    Note over PG: TX2 unblocks -> sees conflict (0 rows inserted)
    Svc->>PG: TX2: SELECT * FROM idempotency_keys WHERE user_id=? AND idempotency_key=K1
    Svc->>Svc: Compare stored request_hash == H1
    alt Hash Matches
        Svc-->>C2: 201 Created (Exact Cached Response + Header Idempotency-Replayed: true)
    else Hash Mismatch (Same Key, Different Payload!)
        Svc-->>C2: 422 Unprocessable Entity (IDEMPOTENCY_KEY_CONFLICT)
    end
```

Why **PostgreSQL-backed transactional idempotency** beats Redis-only idempotency:
- If the transaction fails and rolls back (e.g., transient error), the uncommitted `idempotency_keys` row rolls back automatically so the client can safely retry!
- If the transaction succeeds, the `idempotency_keys` row commits **in the exact same atomic transaction** as the balance & ledger updates — eliminating the Redis/DB dual-write race window!

### 5. Standard API Response JSON Contract

Every single endpoint returns a consistent, predictable JSON envelope (`ApiResponse<T>`):

**Success Response (`200 OK` / `201 Created`)**
```json
{
  "success": true,
  "data": {
    "orderId": "019a7c2b-8f1a-7c00-9b44-1f2e3a4b5c6d",
    "side": "BUY",
    "productCode": "SPIKO-MMF-USD",
    "units": "4.98753117",
    "executedNav": "100.25000000",
    "grossAmount": "500.0000",
    "feeAmount": "1.2500",
    "netAmount": "501.2500",
    "currency": "USD",
    "status": "EXECUTED"
  },
  "error": null,
  "meta": {
    "timestamp": "2026-11-25T16:15:00.123Z",
    "requestId": "req-9f8e7d6c-5b4a",
    "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",
    "pagination": null
  }
}
```

**Error Response (`400` / `401` / `403` / `404` / `409` / `422` / `429` / `500`)**
```json
{
  "success": false,
  "data": null,
  "error": {
    "code": "INSUFFICIENT_FUNDS",
    "message": "Available cash balance is insufficient for this transaction.",
    "retryable": false,
    "details": [
      { "field": "amount", "reason": "Requested 501.2500 USD exceeds available balance 200.0000 USD" }
    ]
  },
  "meta": {
    "timestamp": "2026-11-25T16:15:02.456Z",
    "requestId": "req-1a2b3c4d-9e8f",
    "traceId": "7a8b9c0d1e2f3a4b5c6d7e8f9a0b1c2d",
    "pagination": null
  }
}
```

> [!NOTE]
> Notice three fintech best practices in the payload above:
> - All `BigDecimal` financial values are serialized cleanly with exact precision (strings/plain decimals — never floating-point scientific notation like `1E+6` or IEEE-754 rounding drift).
> - `error.retryable` tells mobile/web/partner clients explicitly whether it is safe to retry with the same `Idempotency-Key` (e.g., `true` on `LOCK_CONTENTION` / `CONCURRENT_MODIFICATION`, `false` on `INSUFFICIENT_FUNDS` / `VALIDATION_FAILED`).
> - Every response embeds `traceId` and `requestId` so a customer support ticket or frontend error can be pasted straight into **Grafana Tempo** and **Grafana Loki** to inspect the exact distributed trace and structured logs in seconds!

### 6. Proper Error Handling Strategy (End-to-End Across All Layers)

In Spring Boot, a common mistake is putting error handling ONLY in `@RestControllerAdvice` — which misses errors thrown earlier in the Servlet Filter Chain (Spring Security `401`/`403`, Rate Limiting `429`) and returns inconsistent HTML/Whitelabel errors. `spiko-fin` unifies **every single error path** into `ApiResponse`:

```mermaid
flowchart LR
    Req["HTTP Request"] --> RL["RateLimitingFilter (429 -> ApiResponse + Retry-After)"]
    RL --> Sec["Spring Security FilterChain"]
    Sec -- "401 Invalid/Expired JWT" --> Entry["RestAuthenticationEntryPoint -> ApiResponse"]
    Sec -- "403 Insufficient Role" --> Denied["RestAccessDeniedHandler -> ApiResponse"]
    Sec --> MVC["DispatcherServlet -> Controller -> Use Case"]
    MVC -- "Any Exception" --> Advice["GlobalExceptionHandler (@RestControllerAdvice) -> ApiResponse"]
```

#### Exhaustive Sealed `DomainException` & `ErrorCode` Mapping

Using a Kotlin `sealed class DomainException` ensures compile-time exhaustiveness — no domain error can ever accidentally fall through as a generic `500`.

| Layer / Exception Source | `ErrorCode` | HTTP Status | `retryable` | Log Level |
| :--- | :--- | :---: | :---: | :--- |
| Bean Validation (`@Valid`, `@Validated`) | `VALIDATION_FAILED` | `400` | `false` | `WARN` (no stacktrace) |
| Missing `Idempotency-Key` header | `MISSING_REQUIRED_HEADER` | `400` | `false` | `WARN` |
| Malformed JSON / invalid enum / bad decimal | `MALFORMED_REQUEST_BODY` | `400` | `false` | `WARN` |
| Bad UUID / path or query param type | `INVALID_PARAMETER` | `400` | `false` | `WARN` |
| Invalid credentials / expired or revoked JWT | `UNAUTHORIZED` / `TOKEN_REUSE_DETECTED` | `401` | `false` | `WARN` (+ security audit log) |
| Role lacks permission / BOLA attempt | `FORBIDDEN` | `403` | `false` | `WARN` (+ security audit log) |
| User / Account / Product / Order / Route missing | `RESOURCE_NOT_FOUND` | `404` | `false` | `WARN` |
| Wrong HTTP verb (`GET` on `POST` route) | `METHOD_NOT_ALLOWED` | `405` | `false` | `WARN` |
| Duplicate email / product code | `RESOURCE_ALREADY_EXISTS` | `409` | `false` | `WARN` |
| Optimistic lock conflict (`@Version`) | `CONCURRENT_MODIFICATION` | `409` | **`true`** | `WARN` |
| Pessimistic lock timeout (`55P03`) | `LOCK_CONTENTION` | `409` | **`true`** | `WARN` (+ metric) |
| Cash balance < withdraw/buy net total | `INSUFFICIENT_FUNDS` | `422` | `false` | `WARN` |
| Holding units < requested sell units | `INSUFFICIENT_HOLDINGS` | `422` | `false` | `WARN` |
| Below product minimum / suspended product | `PRODUCT_NOT_TRADABLE` / `BELOW_MINIMUM_AMOUNT` | `422` | `false` | `WARN` |
| Same `Idempotency-Key` with different payload | `IDEMPOTENCY_KEY_CONFLICT` | `422` | `false` | `WARN` |
| Currency mismatch / unbalanced ledger invariant | `CURRENCY_MISMATCH` / `LEDGER_IMBALANCE` | `422` / `500` | `false` | `WARN` / `ERROR` |
| Redis sliding-window limit exceeded | `RATE_LIMIT_EXCEEDED` | `429` | **`true`** | `WARN` (+ `Retry-After` header) |
| Unhandled runtime / DB outage / unknown bug | `INTERNAL_SERVER_ERROR` | `500` | **`true`** | **`ERROR` (full stacktrace + OTel span error)** |

#### Non-Negotiable Fintech Error Safety Rules
1. **Zero Internal Leakage**: Client responses NEVER expose Java/Kotlin class names, SQL queries, PostgreSQL constraint names, stack traces, or internal IPs. `server.error.include-stacktrace=never` and `spring.mvc.problemdetails.enabled=false` (using our unified `ApiResponse`).
2. **Rollback Guarantee**: Every business `DomainException` thrown inside `@Transactional(rollbackFor = [Throwable::class])` triggers a full database rollback before `GlobalExceptionHandler` serializes the error response.
3. **Observability Correlation**: `5xx` errors automatically record the exception on the active OpenTelemetry span (`Span.error(ex)`) and increment error-rate alerts in Grafana, while expected `4xx` domain rejections log cleanly at `WARN` without waking on-call engineers.

### 7. Observability: Proper Logger, Tracing & Monitoring Dashboard (100% Free Stack)

| Pillar | Tooling (Free / OSS) | Implementation Details |
| :--- | :--- | :--- |
| **Logs** | **SLF4J + Logback + Spring Boot 4 Structured Logging (ECS JSON) + Grafana Loki** | `application-prod.yml` sets `logging.structured.format.console=ecs`; local profile uses human-readable color logs with `[traceId,spanId,requestId]`. OpenTelemetry Logback appender ships structured logs over OTLP to **Loki**. Custom `SensitiveDataMasker` redacts `password`, `Authorization`, `refreshToken`. |
| **Traces** | **OpenTelemetry (`spring-boot-starter-opentelemetry`) + `datasource-micrometer` + Grafana Tempo** | Auto-instruments HTTP MVC, Spring Security, Redis, and JDBC SQL queries. Custom `@Observed(name = "spiko.order.buy")` spans wrap business use cases with low-cardinality tags (`product_type`, `order_side`, `outcome`). Exported via OTLP (`http://localhost:4318`) to **Tempo**. |
| **Metrics & Dashboard** | **Micrometer + OTLP -> Prometheus/Mimir + Grafana (`grafana/otel-lgtm`)** | Auto-provisioned Grafana dashboard (`spiko-fin-overview.json`) showing: (1) HTTP RED metrics (RPS, 4xx/5xx rate, P95/P99 latency), (2) Business metrics (`spiko_orders_total`, `spiko_order_volume_usd`, `spiko_deposits_total`, `spiko_withdrawals_total`, `spiko_idempotency_replays_total`, `spiko_reconciliation_failures_total`), (3) JVM 21 heap/GC/Virtual Threads, (4) HikariCP pool usage & lock wait times. |

### 8. Scalability Blueprint
- **Horizontal Scaling**: Zero server-side HTTP sessions (stateless RS256 JWT + Redis shared rate limit/cache) — spin up N replicas behind a load balancer out of the box.
- **Java 21 Virtual Threads**: `spring.threads.virtual.enabled=true` lets Tomcat handle thousands of concurrent I/O-bound requests without thread-pool exhaustion.
- **Lazy Datasource Connections**: Spring Boot 4.1 `spring.datasource.connection-fetch=lazy` avoids holding precious HikariCP connections during JWT validation or Redis cache hits.
- **Time-Ordered UUIDv7 Primary Keys**: Prevents B-Tree index fragmentation in high-write `ledger_entries` and `investment_orders` tables and prepares for monthly PostgreSQL range partitioning.
- **Read/Write Split & Microservice Extraction Path**: All query services use `@Transactional(readOnly = true)` (ready for PostgreSQL read replicas), and `outbox_events` allows streaming domain events (`OrderExecuted`, `DepositCompleted`) to Kafka/RabbitMQ cleanly later without dual-write bugs.

### 9. Centralized Financial Rounding Mechanism (`FinancialRounding`)
Scattered `.setScale(...)` and `RoundingMode.*` calls across services are a classic source of penny drift and regulatory audit failures in fintech. `spiko-fin` centralizes **every** numeric scale and rounding rule into a single authoritative component (`shared/domain/FinancialRounding.kt`), backed by an extensible `RoundingPolicy` contract:

| Operation | Centralized Method | Output Scale | Rounding Mode | Rationale |
| :--- | :--- | :---: | :---: | :--- |
| **Monetary Amounts** | `FinancialRounding.roundMoney(bd)` | `4` (`NUMERIC(19,4)`) | `HALF_EVEN` | Banker's Rounding eliminates cumulative upward bias over millions of transactions. |
| **Trading Fees (bps)** | `FinancialRounding.calculateFee(gross, feeBps)` | `4` (`NUMERIC(19,4)`) | `HALF_EVEN` | Single policy knob if fee compliance later requires `HALF_UP` / `CEILING`. |
| **NAV / Unit Prices & Avg Cost** | `FinancialRounding.roundPrice(bd)` | `8` (`NUMERIC(19,8)`) | `HALF_EVEN` | Preserves sub-cent NAV & weighted-average cost precision. |
| **Fractional Units (Buy)** | `FinancialRounding.calculateBuyUnits(gross, nav)` | `8` (`NUMERIC(19,8)`) | `DOWN` (truncate) | Guarantees an investor is never credited fractional dust units exceeding paid cash. |
| **Unit Normalization / Sell** | `FinancialRounding.roundUnits(bd)` | `8` (`NUMERIC(19,8)`) | `HALF_EVEN` | Consistent 8-decimal fractional unit representation. |
| **P&L % & Allocation %** | `FinancialRounding.calculatePercentage(num, den)` | `4` | `HALF_EVEN` | Safe zero-denominator handling (`0.0000`) and uniform UI display. |
| **Intermediate Divisions** | `FinancialRounding.divideIntermediate(a, b)` | `DECIMAL128` (34 digits) | `HALF_EVEN` | Prevents double-rounding drift and `Non-terminating decimal expansion` crashes. |

> [!TIP]
> **Automated Anti-Drift Guarantee (ArchUnit)**: `ArchitectureRulesTest` includes a build-failing rule forbidding any production class outside `com.spiko.fin.shared.domain.FinancialRounding` from directly referencing `java.math.RoundingMode` or calling `BigDecimal.setScale(...)`. Every developer and future module is forced by CI to route through the single centralized rounding policy.

---

## REST API Surface Summary

| Module | Method & Path | Auth Role | Idempotency Key | Description |
| :--- | :--- | :--- | :--- | :--- |
| **Auth** | `POST /api/v1/auth/register` | Public | Optional | Register investor & atomically provision `USER_CASH` wallet |
| **Auth** | `POST /api/v1/auth/login` | Public | No | Authenticate & issue RS256 access + rotating refresh token |
| **Auth** | `POST /api/v1/auth/refresh` | Public | No | Rotate refresh token (with family theft detection) |
| **Auth** | `POST /api/v1/auth/logout` | Authenticated | No | Revoke refresh family & denylist access token `jti` in Redis |
| **Account** | `GET /api/v1/accounts/me` | `INVESTOR` | No | Get cash wallet balance & account metadata |
| **Account** | `POST /api/v1/accounts/deposit` | `INVESTOR` | **Required** | Atomic cash deposit + double-entry ledger post |
| **Account** | `POST /api/v1/accounts/withdraw` | `INVESTOR` | **Required** | Atomic cash withdrawal with pessimistic lock & balance guard |
| **Products** | `GET /api/v1/products` | Authenticated | No | List active investment products (filterable by `productType`, paginated) |
| **Products** | `GET /api/v1/products/{id}` | Authenticated | No | Get product details & current NAV (Redis cached) |
| **Products** | `GET /api/v1/products/{id}/prices` | Authenticated | No | Historical NAV price series |
| **Products** | `POST /api/v1/admin/products` | `ADMIN` | Optional | Create a new investment product |
| **Products** | `PATCH /api/v1/admin/products/{id}/price` | `ADMIN` | No | Publish new NAV price (optimistic lock + history + cache evict) |
| **Orders** | `POST /api/v1/orders/buy` | `INVESTOR` | **Required** | Atomic investment purchase (cash debit + fee + holding credit + ledger) |
| **Orders** | `POST /api/v1/orders/sell` | `INVESTOR` | **Required** | Atomic investment redemption (holding debit + realized P&L + cash credit + ledger) |
| **Orders** | `GET /api/v1/orders` | `INVESTOR` | No | Paginated order history (filter by side/product) |
| **Portfolio** | `GET /api/v1/portfolio` | `INVESTOR` | No | Full portfolio summary: cash, holdings, market value, unrealized/realized P&L, allocation % |
| **Ledger** | `GET /api/v1/ledger/me` | `INVESTOR` | No | Paginated immutable audit trail of the investor's cash ledger entries |
| **Ledger** | `GET /api/v1/admin/ledger/reconcile` | `ADMIN`, `AUDITOR` | No | Run real-time double-entry zero-sum & balance reconciliation check |
| **Actuator** | `GET /actuator/health/{liveness,readiness}` | Public | No | Kubernetes-ready health probes (DB + Redis checks) |

---

## Engineering Execution Protocol (Per Phase)

Every phase follows a clean, repeatable workflow so you can **understand, build, run, and verify** the codebase incrementally:

```mermaid
flowchart LR
    A["1. IMPLEMENT (Domain -> Application -> Adapters)"] --> B["2. TEST (Unit Tests for All Logic + Slice / Integration)"]
    B --> C["3. LOCAL BUILD & RUN (gradlew check + bootRun)"]
    C --> D["4. 4-PILLAR PHASE AUDIT (Security / Perf / Clean / Smells)"]
    D --> E["5. PAUSE & WALKTHROUGH (User Sign-Off)"]
```

### Mandatory End-of-Phase 4-Pillar Audit Checklist
Before finishing **any** phase, we run automated gates AND perform a written review covering all 4 pillars:

| Audit Pillar | Automated Gates + Manual Review Criteria |
| :--- | :--- |
| **1. Security Audit** | OWASP checks: input validation (`@Valid`), AuthN/AuthZ & BOLA ownership checks, no hardcoded secrets, Argon2id/RS256 hygiene, PII/token redaction in logs (`SensitiveDataMasker`), zero stacktrace/SQL leakage in errors, rate limiting coverage. |
| **2. Performance Audit** | Zero N+1 queries (inspect Hibernate SQL logs), PostgreSQL index alignment with every `WHERE`/`ORDER BY`, minimal pessimistic lock scope & `lock_timeout`, lazy connection fetch, Redis cache hit/eviction correctness, no unnecessary allocations in hot paths. |
| **3. Clean Code & SOLID Audit** | **ArchUnit** hexagonal boundary pass (`domain` has zero Spring/JPA imports; no cross-module `adapter` leakage; **zero direct `RoundingMode`/`BigDecimal.setScale` outside `FinancialRounding`**), strict SRP per class/method, immutable `val`/data classes, expressive Kotlin naming, clear domain invariants. |
| **4. Code Smell & Duplication Audit** | **Ktlint** (0 formatting violations), **Detekt** (0 complexity, long-method, magic-number, or cognitive-complexity smells), **DRY check** (eliminate duplicated validation/mapping/locking/rounding logic without premature over-abstraction), **JaCoCo ≥ 90% line coverage** on all `**/domain/**` and `**/application/service/**` code introduced in the phase. |

---

## Step-by-Step Implementation Plan (Proposed Changes)

Below is the 8-phase build roadmap. **Every phase is self-contained, builds cleanly, boots locally against Docker Compose, and passes tests** before we pause for your review and move to the next phase. No application code has been written yet.

---

### Phase 1: Project Bootstrap, Quality Gates & Local Docker Infrastructure
Create a runnable, observable Spring Boot 4.1.3 + Kotlin 2.3 + Java 21 skeleton with Docker infrastructure and all automated quality gates active from commit 1.

#### Deliverables (`[NEW]`)
- `spiko-fin/settings.gradle.kts`, `gradle/libs.versions.toml`, `build.gradle.kts`, Gradle Wrapper (`./gradlew` on Gradle 8.14+ / 9.x)
  - Spring Boot `4.1.3`, Kotlin `2.3.21` (`jvm`, `spring`, `jpa`), Java `21` toolchain, `-Xjsr305=strict`, `-Xannotation-default-target=param-property`.
  - Modular Spring Boot 4 starters: `webmvc`, `data-jpa`, `flyway`, `validation`, `security`, `security-oauth2-resource-server`, `data-redis`, `actuator`, `opentelemetry`, `datasource-micrometer-spring-boot`, `springdoc-openapi-starter-webmvc-ui`.
  - Testing & quality plugins: **JUnit 5**, **MockK**, **AssertJ**, **Testcontainers** (`postgresql`, `redis`), **ArchUnit**, **Ktlint**, **Detekt** (`config/detekt/detekt.yml`), **JaCoCo** (configured with ≥ 90% threshold on `domain` & `application.service`).
- `docker-compose.yml` (`postgres:17-alpine`, `redis:7-alpine`, `grafana/otel-lgtm:latest`) & initial Grafana dashboard provisioning skeleton.
- `src/main/resources/application.yml`, `application-local.yml`, `application-prod.yml`, `logback-spring.xml` (Virtual Threads enabled, `connection-fetch=lazy`, `ddl-auto: validate`, `open-in-view: false`, OTLP export, structured ECS JSON in prod).
- `SpikoFinApplication.kt`, minimal bootable security config for `/actuator/health/**` and `/swagger-ui/**` (replaced by full RS256 config in Phase 4), `docs/ARCHITECTURE_PLAN.md` copy, `ArchitectureRulesTest.kt` (hexagonal boundaries + centralized rounding enforcement), and `BaseIntegrationTest.kt` + context smoke test.

#### Local Build, Run & Verification
```bash
docker compose up -d
./gradlew check
./gradlew bootRun --args='--spring.profiles.active=local'
curl -s http://localhost:8080/actuator/health
```
- Verify PostgreSQL, Redis, and Grafana LGTM (`http://localhost:3000`) are healthy and receiving initial telemetry.
- **End-of-Phase Audit**: Verify zero secrets in `application.yml`, clean Docker network/ports, Ktlint + Detekt + ArchUnit + JaCoCo gates active -> **Pause & Walkthrough**.

---

### Phase 2: Shared Kernel, Centralized Rounding, Standard API Contract, Error Handling & Observability (App + DB Resource Monitoring)
Build and test all cross-cutting domain value objects, centralized financial rounding engine, standardized JSON responses, unified error handling across filters & MVC, structured logging/masking, rate limiting, metrics, and **full CPU/RAM + PostgreSQL database monitoring**.

#### Implementation (`[NEW]` / `[MODIFY]`)
- `shared/domain/`: `FinancialRounding.kt` (single authoritative rounding policy for money, fees, NAV/prices, fractional buy/sell units, percentages, and `DECIMAL128` intermediates), `Money.kt`, `Quantity.kt`, `Identifiers.kt`, `ErrorCode.kt`, `DomainException.kt`, `ClockProvider.kt`.
- `shared/web/`: `ApiResponse.kt`, `PageResponse.kt`, `GlobalExceptionHandler.kt`, `RestAuthenticationEntryPoint.kt`, `RestAccessDeniedHandler.kt`, `CorrelationIdFilter.kt`, `RateLimitingFilter.kt` (Redis Lua sliding window), shared error JSON writer helper (no serialization duplication across filters & advice).
- `shared/observability/`: `FintechMetrics.kt`, `AuditLogger.kt`, `SensitiveDataMasker.kt`.
- `shared/config/`: `JacksonConfig.kt`, `RedisConfig.kt`, `OpenApiConfig.kt`, `ObservabilityConfig.kt`.
- **App & Database Resource Monitoring (`docker-compose.yml` + Grafana)**:
  - Add **`postgres_exporter`** (`prometheuscommunity/postgres-exporter`) for PostgreSQL internal metrics (active/idle connections, buffer cache hit ratio, deadlocks, lock waits, tx commits/rollbacks, DB size).
  - Add **`cAdvisor`** (`gcr.io/cadvisor/cadvisor`) for real-time **CPU % & RAM usage** of the PostgreSQL and Redis containers.
  - Configure Prometheus scrape targets in `otel-lgtm` to collect `postgres_exporter` and `cAdvisor` metrics alongside `spiko-fin` OTLP metrics.
  - Expand `docker/grafana/dashboards/spiko-fin-overview.json` with **App CPU % & JVM RAM**, **PostgreSQL Container CPU & RAM**, and **PostgreSQL Connections / Cache Hit / Deadlocks** panels.

#### Unit & Slice Tests (`JUnit 5 + MockK + AssertJ`)
- `unit/shared/FinancialRoundingTest.kt` (`@ParameterizedTest`): Banker's Rounding tie cases (`2.5 -> 2`, `3.5 -> 4`), non-terminating divisions (`1/3`, `100/3`), buy-unit `DOWN` truncation, fee bps edge cases, zero-denominator percentage safety.
- `unit/shared/MoneyAndQuantityTest.kt`: `USD` default + explicit currency arithmetic, scale `4` (`Money`) & `8` (`Quantity`), delegation to `FinancialRounding`, currency mismatch exception, negative/zero validation.
- `unit/shared/RequestHasherTest.kt`: Deterministic SHA-256 hash across equivalent JSON payloads & field orderings.
- `unit/shared/SensitiveDataMaskerTest.kt`: Redacts passwords, Bearer JWTs, refresh tokens, and masks emails.
- `slice/ApiContractWebMvcTest.kt` & `slice/GlobalExceptionHandlerTest.kt`: Verifies standard `ApiResponse<T>` envelope (including `error.retryable`, `traceId`, `requestId`), every `DomainException` mapping, `@Valid` errors, malformed JSON, missing `Idempotency-Key`, `401`/`403` filter-chain responses, `429` with `Retry-After`, and safe `500` with zero stack-trace leakage.

#### Local Build, Run & Verification
```bash
docker compose up -d
./gradlew check jacocoTestReport jacocoTestCoverageVerification
./gradlew bootRun --args='--spring.profiles.active=local'
# Verify 404 returns standard ApiResponse JSON with traceId (no Whitelabel HTML)
curl -i http://localhost:8080/api/v1/does-not-exist
```
- Verify live **App CPU/RAM**, **PostgreSQL Container CPU/RAM**, and **PostgreSQL DB Health** series in Prometheus & Grafana (`spiko-fin-overview` dashboard).
- **End-of-Phase 4-Pillar Audit**: Security (zero error leakage, PII masking, rate limit headers, loopback-only exporter ports), Performance (Lua script atomicity, zero reflection overhead, low-overhead scrape intervals), Clean Code (pure `shared/domain` verified by ArchUnit), Smells/Duplication (Ktlint + Detekt + JaCoCo ≥ 90%) -> **Pause & Walkthrough**.

---

### Phase 3: Database Schema (Flyway `V1`–`V6`), Immutability Triggers & Transactional Idempotency / Outbox
Establish the complete ACID PostgreSQL schema and the reusable transactional primitives (`IdempotencyService` + `OutboxEventPublisher`) so every domain module built in Phases 4–7 plugs directly into real, validated tables.

#### Implementation (`[NEW]`)
- `src/main/resources/db/migration/`:
  - `V1__create_auth_tables.sql` (`users`, `refresh_tokens`)
  - `V2__create_cash_accounts_and_ledger.sql` (`cash_accounts` with `currency VARCHAR(3) DEFAULT 'USD'` & `CHECK`, `ledger_transactions`, `ledger_entries`, seeded `SYSTEM_CASH_CLEARING`, `SYSTEM_INVESTMENT_POOL`, `SYSTEM_FEE_REVENUE` accounts in `USD`)
  - `V3__create_ledger_immutability_triggers.sql` (`prevent_ledger_mutation()` trigger blocking `UPDATE`/`DELETE`)
  - `V4__create_investment_products_and_prices.sql` (`investment_products`, `product_price_history`, seeded initial `USD` sample products for local dev)
  - `V5__create_orders_and_portfolio_holdings.sql` (`investment_orders`, `portfolio_holdings` with `CHECK (units >= 0)`)
  - `V6__create_idempotency_and_outbox_tables.sql` (`idempotency_keys`, `outbox_events`)
- `shared/idempotency/`: `IdempotencyKeyEntity.kt`, `IdempotencyRepository.kt`, `IdempotencyService.kt`.
- `shared/outbox/`: `OutboxEventEntity.kt`, `OutboxEventRepository.kt`, `OutboxEventPublisher.kt`.

#### Unit & Integration Tests
- `unit/shared/IdempotencyServiceTest.kt`: New key executes block & persists cached JSON; replay with matching payload hash returns cached response without re-executing; replay with different payload hash throws `IDEMPOTENCY_KEY_CONFLICT (422)`.
- `integration/LedgerImmutabilityTest.kt`: Direct SQL `UPDATE` and `DELETE` on `ledger_transactions` and `ledger_entries` rejected by PostgreSQL trigger.
- `integration/IdempotencyDuplicateTest.kt`: 10 concurrent threads submitting the exact same `Idempotency-Key` -> executes exactly **once**; altered payload with same key -> `422`.

#### Local Build, Run & Verification
```bash
docker compose up -d
./gradlew check jacocoTestReport jacocoTestCoverageVerification
./gradlew bootRun --args='--spring.profiles.active=local'
# Inspect Flyway schema history & tables in local PostgreSQL
docker compose exec postgres psql -U spiko -d spiko_fin -c "\dt"
```
- **End-of-Phase 4-Pillar Audit**: Security (SQL parameterization, least-privilege constraints), Performance (B-Tree/partial indexes, UUIDv7 ordering, unique-index lock efficiency), Clean Code (clean separation of JPA entities), Smells/Duplication (Ktlint + Detekt + JaCoCo ≥ 90%) -> **Pause & Walkthrough**.

---

### Phase 4: Authentication & Authorization Module (`auth`)
Implement self-contained RS256 JWT authentication, Argon2id password hashing, rotating refresh tokens with reuse/theft detection, instant Redis logout denylist, and RBAC security rules.

#### Implementation (`[NEW]`)
- `shared/config/JwtKeyConfig.kt`, `shared/config/SecurityConfig.kt` (stateless `SecurityFilterChain`, RS256 `NimbusJwtEncoder`/`Decoder`, Redis JTI denylist validator, `@EnableMethodSecurity`).
- `auth/domain/`, `auth/application/{port/in, port/out, service}`, `auth/adapter/{in/web, out/persistence, out/redis}`.
- Endpoints: `POST /api/v1/auth/{register,login,refresh,logout}` + shared principal/userId resolver for downstream controllers.

#### Unit & Integration Tests
- `unit/auth/JwtTokenProviderTest.kt`: Verifies RS256 signature, `sub`, `jti`, `roles`, `iss`, expiry claims, and opaque refresh token SHA-256 hashing.
- `unit/auth/AuthServiceTest.kt`: Register creates user + initial `0.0000 USD` `USER_CASH` wallet; duplicate email throws `RESOURCE_ALREADY_EXISTS`; login succeeds/fails properly; refresh rotates token; replaying a revoked refresh token revokes the entire `token_family_id` and throws `TOKEN_REUSE_DETECTED`; logout revokes family + denylists access `jti`.
- `integration/AuthFlowIntegrationTest.kt`: End-to-end HTTP register -> login -> access protected route -> refresh rotation -> theft detection -> logout -> denylisted JWT rejected with `401` -> RBAC `INVESTOR` accessing `/api/v1/admin/**` rejected with `403 ApiResponse`.

#### Local Build, Run & Verification
```bash
./gradlew check jacocoTestReport jacocoTestCoverageVerification
./gradlew bootRun --args='--spring.profiles.active=local'
# Smoke test register + login + refresh + logout via Swagger UI or curl
```
- **End-of-Phase 4-Pillar Audit**: Security (Argon2id params, RS256 key handling, no password/token in logs, constant-time auth failure messages preventing user enumeration, rate limit on `/auth/**`), Performance (Redis denylist O(1) lookup, indexed token_hash), Clean Code & ArchUnit, Smells/Duplication + JaCoCo ≥ 90% -> **Pause & Walkthrough**.

---

### Phase 5: Immutable Double-Entry Ledger (`ledger`) & Cash Wallet (`account`)
Implement the core double-entry accounting engine, investor `USD` cash wallet (`DEPOSIT` & `WITHDRAW`), deterministic pessimistic locking, strict atomicity, ledger audit history, and zero-sum reconciliation.

#### Implementation (`[NEW]`)
- `ledger/**` (`LedgerPostingService`, `ReconciliationService`, `GET /api/v1/ledger/me`, `GET /api/v1/admin/ledger/reconcile`).
- `account/**` (`CashAccount`, `CashAccountService`, canonical lock-ordering helper reusable in Phase 7, `GET /api/v1/accounts/me`, `POST /api/v1/accounts/deposit`, `POST /api/v1/accounts/withdraw`).

#### Unit & Integration Tests
- `unit/ledger/LedgerTransactionInvariantTest.kt`: Rejects `< 2` entries, non-positive amounts, currency mismatch, or `SUM(DEBIT) != SUM(CREDIT)`; accepts balanced 2-leg & 3-leg journals.
- `unit/ledger/LedgerPostingServiceTest.kt` & `unit/ledger/ReconciliationServiceTest.kt`: Balanced posting, drift detection, critical metric alert on imbalance.
- `unit/account/CashAccountDomainTest.kt`: `credit()`, `debit()`, insufficient funds (`422`), frozen account rejection, currency mismatch.
- `unit/account/CashAccountServiceTest.kt`: Deposit & withdraw orchestration, **asserts accounts are locked in canonical `id ASC` order**, ledger + outbox called atomically.
- `integration/CashWalletIntegrationTest.kt`, `integration/ConcurrencyRaceConditionTest.kt` (20 concurrent withdrawals -> zero overdraft, exact balance & ledger sum), and `integration/AtomicityRollbackTest.kt` (simulated failure mid-transaction -> 100% rollback across cash, ledger, idempotency, outbox).

#### Local Build, Run & Verification
```bash
./gradlew check jacocoTestReport jacocoTestCoverageVerification
./gradlew bootRun --args='--spring.profiles.active=local'
# Smoke test Deposit (with Idempotency-Key + replay) -> Withdraw -> GET /ledger/me -> GET /admin/ledger/reconcile
```
- **End-of-Phase 4-Pillar Audit**: Security (BOLA ownership check — userId strictly from JWT, `ADMIN`/`AUDITOR` guard on reconciliation), Performance (`lock_timeout`, query count per deposit/withdraw, indexed `ledger_entries(account_id, created_at)`), Clean Code & ArchUnit, Smells/Duplication + JaCoCo ≥ 90% -> **Pause & Walkthrough**.

---

### Phase 6: Multi-Product Investment Catalog (`product`)
Implement the multi-product investment catalog (`MUTUAL_FUND`, `BOND`, `EQUITY`, `MONEY_MARKET`, `GOLD`) with Redis read caching, Admin management, optimistic locking (`@Version`), and historical NAV price tracking.

#### Implementation (`[NEW]`)
- `product/domain/`, `product/application/`, `product/adapter/{in/web, out/persistence, out/redis}`.
- Endpoints: `GET /api/v1/products`, `GET /api/v1/products/{id}`, `GET /api/v1/products/{id}/prices`, `POST /api/v1/admin/products`, `PATCH /api/v1/admin/products/{id}/price`.

#### Unit & Integration Tests
- `unit/product/InvestmentProductDomainTest.kt`: Validates `navPrice > 0`, `minInvestmentAmount > 0`, `feeBps` bounds (`0..10000`), `ACTIVE`/`SUSPENDED` tradability rules, and price update invariants.
- `unit/product/ProductServiceTest.kt`: Listing & filtering by `ProductType`, cache-hit vs cache-miss behavior, cache eviction on Admin NAV update, and appending to `product_price_history`.
- `integration/ProductCatalogIntegrationTest.kt`: Investor reads catalog + price history (cached in Redis); Admin creates product & updates NAV (history appended + cache invalidated); non-admin rejected with `403`; stale optimistic version rejected with `409 CONCURRENT_MODIFICATION`.

#### Local Build, Run & Verification
```bash
./gradlew check jacocoTestReport jacocoTestCoverageVerification
./gradlew bootRun --args='--spring.profiles.active=local'
# Smoke test listing seeded USD products, updating NAV as Admin, and inspecting /prices history
```
- **End-of-Phase 4-Pillar Audit**: Security (`@PreAuthorize("hasRole('ADMIN')")` on mutations, validation bounds), Performance (Redis TTL & cache invalidation, zero N+1, indexed `(product_id, effective_at DESC)`), Clean Code & ArchUnit, Smells/Duplication + JaCoCo ≥ 90% -> **Pause & Walkthrough**.

---

### Phase 7: Trading Engine (`order`) & Portfolio Analytics (`portfolio`)
Implement atomic `BUY` & `SELL` investment order execution (with fee math, weighted-average cost basis, realized P&L, 3-leg double-entry ledger, canonical locking, idempotency, outbox) and real-time Portfolio valuation & asset allocation.

#### Implementation (`[NEW]`)
- `portfolio/**`: `PortfolioHolding`, `PortfolioSummary`, `PortfolioService`, `GET /api/v1/portfolio`, `GET /api/v1/portfolio/holdings/{productId}`.
- `order/**`: `PricingCalculator`, `InvestmentOrder`, `OrderExecutionService`, `POST /api/v1/orders/buy`, `POST /api/v1/orders/sell`, `GET /api/v1/orders`.

#### Unit & Integration Tests
- `unit/order/PricingCalculatorTest.kt` (`@ParameterizedTest`): Exhaustive buy/sell gross, fee (`feeBps`), net, fractional units (`scale=8`), and `HALF_EVEN` rounding boundary cases across all 5 product types.
- `unit/portfolio/PortfolioHoldingDomainTest.kt`: First buy, subsequent buys at different NAVs (weighted-average cost basis formula), partial sell (realized P&L + unchanged avg cost), full sell (`units == 0`), selling more than owned (`422 INSUFFICIENT_HOLDINGS`).
- `unit/portfolio/PortfolioServiceTest.kt`: Multi-product valuation, unrealized P&L (amount & %), realized P&L, total net worth (`cash + marketValue`), allocation % summing cleanly by `ProductType`.
- `unit/order/OrderExecutionServiceTest.kt`: Orchestration for Buy & Sell, suspended product (`422`), below min investment (`422`), insufficient cash/units (`422`), canonical lock ordering (`cash_accounts` by `id ASC` then `portfolio_holdings`), 3-leg double-entry ledger call, outbox event, metrics.
- `integration/TradingAndPortfolioIntegrationTest.kt`: Full lifecycle (Register -> Deposit -> Buy Money Market + Gold -> Admin NAV Increase -> Inspect Portfolio Unrealized P&L & Allocation -> Partial Sell -> Verify Realized P&L & Cash Credit -> Withdraw -> Ledger Reconcile `balanced: true`) + Concurrent Buy/Sell Race Test + Buy/Sell Atomicity Rollback Test.

#### Local Build, Run & Verification
```bash
./gradlew check jacocoTestReport jacocoTestCoverageVerification
./gradlew bootRun --args='--spring.profiles.active=local'
# Smoke test full investment flow + verify Tempo trace waterfall & custom business metrics in Grafana
```
- **End-of-Phase 4-Pillar Audit**: Security (BOLA ownership, rate limiting on `/orders/**`, strict positive amount/unit bounds), Performance (single query join for portfolio valuation — zero N+1; canonical lock order verified; lazy connections), Clean Code & ArchUnit, Smells/Duplication + JaCoCo ≥ 90% -> **Pause & Walkthrough**.

---

### Phase 8: Full-System Stress Verification, Grafana Dashboard Provisioning & Final Release Audit
Finalize production polish, dashboard visualizations, OpenAPI docs, end-to-end stress/soak verification, and a full-repository 4-pillar audit.

#### Deliverables & Verification
- Finalize pre-provisioned `docker/grafana/dashboards/spiko-fin-overview.json` (RED HTTP metrics, `spiko_orders_total`, `spiko_order_volume_usd`, `spiko_deposits_total`, `spiko_withdrawals_total`, `spiko_idempotency_replays_total`, `spiko_reconciliation_failures_total`, JVM 21 Virtual Threads, HikariCP).
- Multi-stage `Dockerfile` build verification + `README.md` with local quickstart, architecture overview, and `curl` cookbook.
- Run complete verification suite:
  ```bash
  ./gradlew clean check jacocoTestReport jacocoTestCoverageVerification
  ```
- Perform **Final Full-Repository 4-Pillar Audit** (Security, Performance, Clean Code/SOLID, Code Smell/Duplication across all modules) and create `walkthrough.md` with test & dashboard results.

---

## Verification Summary (Commands Used Across Phases)

```bash
# Start local Docker dependencies (PostgreSQL 17, Redis 7, Grafana LGTM)
docker compose up -d

# Run full automated verification (Ktlint, Detekt, Unit Tests, JaCoCo >=90%, ArchUnit, Slice & Testcontainers)
./gradlew check

# Run only pure-JVM unit tests + ArchUnit (no Docker required, < 2s)
./gradlew test --tests "com.spiko.fin.unit.*" --tests "com.spiko.fin.ArchitectureRulesTest"

# Generate HTML coverage report (build/reports/jacoco/test/html/index.html)
./gradlew jacocoTestReport jacocoTestCoverageVerification

# Run application locally with dev profile (Swagger UI :8080/swagger-ui/index.html, Grafana :3000)
./gradlew bootRun --args='--spring.profiles.active=local'
```

---

## Ready for Approval

All preferences are locked in (`USD` default + `currency` column everywhere, phase-by-phase buildable/runnable/testable milestones, **implement-then-test** with full unit & integration coverage and JaCoCo ≥ 90% gate, and a **4-Pillar End-of-Phase Audit**).

Reply **"approve"** (or click **Proceed**) when you're ready to begin **Phase 1: Project Bootstrap, Quality Gates & Local Docker Infrastructure**!
