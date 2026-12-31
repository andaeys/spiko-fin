# `spiko-fin` — Phase 6 Documentation: Multi-Product Investment Catalog (`product`)

> **Scope**: Pure hexagonal product catalog module (`com.spiko.fin.product`), append-only NAV price history (`V4`), transactional idempotency & outbox event publishing (`V6`), Redis 7 O(1) epoch-based caching with post-commit invalidation and fail-open resilience, optimistic-locked administrative lifecycle mutations, RBAC-protected REST endpoints, and the Phase 7 trading/portfolio integration seam.

---

## 1. Hexagonal Module Architecture & Cross-Phase Seams

Phase 6 preserves the strict **Hexagonal (Ports & Adapters)** boundaries enforced automatically on every build by `ArchitectureRulesTest`:

- **Domain Purity**: `com.spiko.fin.product.domain` (`InvestmentProduct`, `ProductPricePoint`, `ProductType`, `ProductStatus`) is 100% pure Kotlin with zero `org.springframework`, `jakarta.persistence`, `org.hibernate`, Jackson, or Redis imports.
- **Port Isolation**: `ProductService` implements `ListProductsUseCase`, `GetProductUseCase`, and `ManageProductUseCase`, depending strictly on outbound ports (`ProductRepositoryPort`, `ProductCachePort`) and shared kernel abstractions (`ClockProvider`, `IdempotencyService`, `OutboxEventPublisher`, `AuditLogger`).
- **Adapter Containment**: Persistence (`ProductPersistenceAdapter`, JPA entities/repositories) and caching (`RedisProductCacheAdapter`) reside strictly under `product/adapter/out/`; REST controllers and DTOs reside strictly under `product/adapter/in/web/`.
- **Single Authoritative Rounding Engine**: All NAV rounding routes exclusively through `FinancialRounding.roundPrice` (scale `8`, `HALF_EVEN`); zero `RoundingMode`, `BigDecimal.setScale`, `Double`, or `Float` appear inside the `product` module.
- **Phase 7 Seam**: Future `order` / `portfolio` modules depend strictly on `product.application.port.in.GetProductUseCase` and `product.domain.InvestmentProduct` (never on `product.application.service` or `product.adapter`).

```mermaid
flowchart LR
    Client["Web / Mobile / Postman"]

    subgraph Phase7["Phase 7 Modules (Future Seam: order / portfolio)"]
        OrderSvc["Order Execution & Portfolio Valuation"]
    end

    subgraph ProductMod["product Module (Hexagonal)"]
        subgraph InboundWeb["adapter/in/web"]
            ProdCtrl["ProductController (/api/v1/products)"]
            AdminCtrl["AdminProductController (/api/v1/admin/products)"]
        end

        subgraph PortsIn["application/port/in"]
            ListUC["ListProductsUseCase"]
            GetUC["GetProductUseCase"]
            ManageUC["ManageProductUseCase"]
        end

        subgraph AppSvc["application/service"]
            ProdSvc["ProductService"]
        end

        subgraph Domain["domain (Pure Kotlin)"]
            ProdDom["InvestmentProduct, ProductPricePoint, ProductType, ProductStatus"]
        end

        subgraph PortsOut["application/port/out"]
            RepoPort["ProductRepositoryPort"]
            CachePort["ProductCachePort"]
        end

        subgraph OutAdapters["adapter/out"]
            PersistAdp["persistence: ProductPersistenceAdapter"]
            RedisAdp["redis: RedisProductCacheAdapter"]
        end
    end

    subgraph SharedKernel["shared Kernel"]
        SharedSec["SecurityConfig + @CurrentUser"]
        SharedDom["shared/domain: Money, UuidV7, FinancialRounding"]
        SharedIdem["shared/idempotency: IdempotencyService"]
        SharedOutbox["shared/outbox: OutboxEventPublisher"]
        SharedObs["shared/observability: AuditLogger + @Observed"]
    end

    PG[("PostgreSQL 17 (V4, V6)")]
    Redis[("Redis 7 (Epoch Cache)")]

    Client --> SharedSec
    SharedSec --> ProdCtrl
    SharedSec --> AdminCtrl

    ProdCtrl --> ListUC
    ProdCtrl --> GetUC
    AdminCtrl --> ListUC
    AdminCtrl --> ManageUC

    OrderSvc -- "Phase 7 seam (port/in + domain)" --> GetUC
    OrderSvc -- "requireTradable / requireMinimumInvestment" --> ProdDom

    ListUC -. "implemented by" .-> ProdSvc
    GetUC -. "implemented by" .-> ProdSvc
    ManageUC -. "implemented by" .-> ProdSvc

    ProdSvc --> ProdDom
    ProdSvc --> RepoPort
    ProdSvc --> CachePort
    ProdSvc --> SharedDom
    ProdSvc --> SharedIdem
    ProdSvc --> SharedOutbox
    ProdSvc --> SharedObs

    PersistAdp -. "implements" .-> RepoPort
    RedisAdp -. "implements" .-> CachePort

    PersistAdp --> PG
    SharedIdem --> PG
    SharedOutbox --> PG
    RedisAdp --> Redis
```

---

## 2. Domain Model & Invariants

All monetary amounts and prices use arbitrary-precision `BigDecimal` backed by `FinancialRounding`. Domain constructors fail fast with structured `DomainException` subclasses mapped deterministically to `ErrorCode` responses — invalid state is never silently coerced.

### 2.1 Domain Types & Invariants Table

| Type | Kind | Fields / Values | Invariants & Enforcement | Error Mapping |
| :--- | :--- | :--- | :--- | :--- |
| `ProductType` | `enum class` | `MUTUAL_FUND`, `BOND`, `EQUITY`, `MONEY_MARKET`, `GOLD` | Asset class classification stored as `VARCHAR(32)` (`EnumType.STRING`). | `400 INVALID_PARAMETER` / `MALFORMED_REQUEST_BODY` |
| `ProductStatus` | `enum class` | `ACTIVE`, `SUSPENDED` | Trading lifecycle state stored as `VARCHAR(20)` (`EnumType.STRING`). New products always start as `ACTIVE`. | `400 INVALID_PARAMETER` / `MALFORMED_REQUEST_BODY` |
| `ProductPricePoint` | `data class` | `id: UUID`, `productId: ProductId`, `navPrice: BigDecimal`, `effectiveAt: Instant` | Append-only NAV snapshot using `UuidV7.next()`. `validateAndRoundNavPrice` checks `rawNav > 0`, applies `FinancialRounding.roundPrice` (scale `8`, `HALF_EVEN`), then re-checks `rounded > 0` so sub-half-unit dust (e.g. `0.000000001`) that rounds to `0.00000000` is rejected. `init` also rejects `navPrice <= 0`. | `422 INVALID_AMOUNT` (`field: navPrice`) |
| `InvestmentProduct` (`code`) | `String` | Immutable (`updatable = false`), unique in DB | `create(...)` applies `trim().uppercase()`. `init` requires normalized value, length `2..64`, matching `^[A-Z0-9][A-Z0-9_-]*$`. | `400 VALIDATION_FAILED` (`field: code`) |
| `InvestmentProduct` (`name`) | `String` | Mutable catalog display name | `create(...)` applies `trim()`. `init` requires trimmed value with length `2..255`. | `400 VALIDATION_FAILED` (`field: name`) |
| `InvestmentProduct` (`currency`) | `String` | Immutable (`updatable = false`), default `USD` | Validated via `Money.validateCurrency` (trimmed uppercase 3-letter ISO-4217). Must match `minInvestmentAmount.currency`. | `400 VALIDATION_FAILED` / `422 CURRENCY_MISMATCH` |
| `InvestmentProduct` (`currentNav`) | `BigDecimal` | `NUMERIC(19, 8)` | Strictly positive (`> 0`). Normalized in `create(...)` and `updateNav(...)` via `ProductPricePoint.validateAndRoundNavPrice` (`FinancialRounding.roundPrice`, scale `8`, `HALF_EVEN`). | `422 INVALID_AMOUNT` (`field: currentNav` / `navPrice`) |
| `InvestmentProduct` (`minInvestmentAmount`) | `Money` | `NUMERIC(19, 4)` + ISO currency | Normalized to scale `4`, `HALF_EVEN` via `Money.of(...)`. Must satisfy `requirePositive("minInvestmentAmount")` (`> 0`). | `422 INVALID_AMOUNT` (`field: minInvestmentAmount`) |
| `InvestmentProduct` (`feeBps`) | `Int` | Basis points (`1 bps = 0.01%`) | Must be within `FinancialRounding.MIN_FEE_BPS..FinancialRounding.MAX_FEE_BPS` (`0..10_000`). | `400 VALIDATION_FAILED` (`field: feeBps`) |
| `InvestmentProduct` (`version`) | `Long` | Optimistic lock counter | Starts at `0L`. `init` rejects `version < 0L`. Managed by JPA `@Version` on updates. | `400 VALIDATION_FAILED` / `409 CONCURRENT_MODIFICATION` |
| `InvestmentProduct` (`updateNav`) | Behavior | `(newNav: BigDecimal, now: Instant) -> NavUpdateResult` | Rounds `newNav` via `ProductPricePoint.validateAndRoundNavPrice`, returns updated `InvestmentProduct` plus matching append-only `ProductPricePoint` sharing exact `now`. | `422 INVALID_AMOUNT` |
| `InvestmentProduct` (`suspend` / `activate` / `transitionStatus`) | Behavior | `(targetStatus: ProductStatus, now: Instant) -> InvestmentProduct` | Returns immutable copy with updated `status` and `updatedAt`. | — |
| `InvestmentProduct` (`requireTradable`) | Guard | `() -> Unit` | Requires `status == ProductStatus.ACTIVE`. Used by Phase 7 buy/sell order execution. | `422 PRODUCT_NOT_TRADABLE` (`field: status`) |
| `InvestmentProduct` (`requireMinimumInvestment`) | Guard | `(amount: Money) -> Unit` | Checks `minInvestmentAmount.requireSameCurrency(amount)` then `amount >= minInvestmentAmount`. Used by Phase 7 buy order validation. | `422 CURRENCY_MISMATCH` / `422 BELOW_MINIMUM_AMOUNT` |

### 2.2 Financial Rounding Rules (`FinancialRounding`)

| Measurement | Scale | Rounding Mode | Applied Where |
| :--- | :---: | :---: | :--- |
| NAV Prices (`currentNav`, `navPrice`) | `8` (`PRICE_SCALE`) | `HALF_EVEN` | `FinancialRounding.roundPrice(...)` via `ProductPricePoint.validateAndRoundNavPrice(...)` and `InvestmentProductJpaEntity.toDomain()` |
| Minimum Investment Amount (`minInvestmentAmount`) | `4` (`MONEY_SCALE`) | `HALF_EVEN` | `Money.of(...)` -> `FinancialRounding.roundMoney(...)` |
| Fee Basis Points (`feeBps`) | Integer `0..10000` | Exact (`DECIMAL128` -> scale `4`, `HALF_EVEN` when calculated) | `FinancialRounding.calculateFee(...)` (Phase 7 fee engine) |
| JSON Wire Serialization (`BigDecimal`) | Preserved exact scale | Plain string (no scientific notation / IEEE-754 float) | `JacksonConfig` (`PlainStringBigDecimalSerializer`) |

---

## 3. Seeded USD Investment Catalog (`V4`)

Flyway migration `V4__create_investment_products_and_prices.sql` creates `investment_products` and `product_price_history` (with composite descending index `idx_product_price_history_product_effective (product_id, effective_at DESC)`), and seeds **5 active USD products** covering every `ProductType` along with matching initial NAV price history records:

| Product ID | Code | Name | Product Type | Currency | Initial `current_nav` | `min_investment_amount` | `fee_bps` | Status | Version | Initial Price History ID |
| :--- | :--- | :--- | :--- | :---: | ---: | ---: | ---: | :---: | :---: | :--- |
| `00000000-0000-7000-8000-000000000101` | `SPIKO-MMF-USD` | Spiko USD Money Market Fund | `MONEY_MARKET` | `USD` | `100.25000000` | `10.0000` | `10` | `ACTIVE` | `0` | `00000000-0000-7000-8000-000000000201` |
| `00000000-0000-7000-8000-000000000102` | `SPIKO-BND-USD` | Spiko US Treasury Bond Fund | `BOND` | `USD` | `102.50000000` | `50.0000` | `15` | `ACTIVE` | `0` | `00000000-0000-7000-8000-000000000202` |
| `00000000-0000-7000-8000-000000000103` | `SPIKO-MF-USD` | Spiko Global Balanced Mutual Fund | `MUTUAL_FUND` | `USD` | `125.00000000` | `25.0000` | `25` | `ACTIVE` | `0` | `00000000-0000-7000-8000-000000000203` |
| `00000000-0000-7000-8000-000000000104` | `SPIKO-EQ-USD` | Spiko US Large Cap Equity ETF | `EQUITY` | `USD` | `210.75000000` | `50.0000` | `20` | `ACTIVE` | `0` | `00000000-0000-7000-8000-000000000204` |
| `00000000-0000-7000-8000-000000000105` | `SPIKO-GLD-USD` | Spiko Physical Gold Trust | `GOLD` | `USD` | `85.40000000` | `25.0000` | `30` | `ACTIVE` | `0` | `00000000-0000-7000-8000-000000000205` |

### 3.1 Database Schema (`V4` + `V6` Integration)

```mermaid
erDiagram
    investment_products ||--o{ product_price_history : "appends NAV history"
    investment_products ||--o{ outbox_events : "publishes INVESTMENT_PRODUCT events"
    users ||--o{ idempotency_keys : "scopes admin create keys"

    investment_products {
        uuid id PK "UUIDv7 or seeded V4 UUID"
        varchar code UK "VARCHAR(64), immutable"
        varchar name "VARCHAR(255)"
        varchar product_type "MUTUAL_FUND | BOND | EQUITY | MONEY_MARKET | GOLD"
        varchar currency "3-char ISO-4217 (default USD)"
        numeric current_nav "NUMERIC(19,8), > 0"
        numeric min_investment_amount "NUMERIC(19,4), > 0"
        integer fee_bps "0..10000"
        varchar status "ACTIVE | SUSPENDED"
        bigint version "Optimistic lock (@Version)"
        timestamptz updated_at
    }

    product_price_history {
        uuid id PK "UUIDv7 or seeded V4 UUID (append-only)"
        uuid product_id FK "References investment_products"
        numeric nav_price "NUMERIC(19,8), > 0"
        timestamptz effective_at "Indexed DESC with product_id"
    }

    idempotency_keys {
        uuid id PK "UUIDv7"
        uuid user_id FK "Admin actor UUID (jwt.sub)"
        varchar idempotency_key "Optional header, max 64 chars"
        varchar request_hash "64-char SHA-256 hex digest"
        varchar status "IN_PROGRESS | COMPLETED | FAILED"
        integer response_status "201 for product create"
        jsonb response_body "Flat CachedCreatedProductReceipt"
        timestamptz created_at
        timestamptz expires_at
    }

    outbox_events {
        uuid id PK "UUIDv7"
        varchar aggregate_type "INVESTMENT_PRODUCT"
        uuid aggregate_id "investment_products.id"
        varchar event_type "ProductCreated | ProductNavUpdated | ProductStatusUpdated"
        jsonb payload "Event payload JSON"
        varchar status "PENDING | PUBLISHED"
        timestamptz created_at
    }
```

> **Note**: Both `investment_products` and `product_price_history` are already referenced by Phase 7 foreign keys in `V5__create_orders_and_portfolio_holdings.sql` (`investment_orders.product_id`, `portfolio_holdings.product_id`).

---

## 4. Redis O(1) Epoch Caching & Post-Commit Invalidation

Product catalog listings, product details, and historical price pages are read-heavy endpoints backed by `RedisProductCacheAdapter` (`StringRedisTemplate` + Jackson 3 `ObjectMapper`).

### 4.1 Key Schema & TTL Policy (`RedisConfig`)

| Cache Entry | Redis Key Pattern | TTL | Invalidation Strategy |
| :--- | :--- | :---: | :--- |
| **Product Detail** | `spiko:cache:product-catalog:item:{productId}` | `60s` (`CACHE_PRODUCT_CATALOG`) | Direct O(1) `DEL` on product NAV/status update |
| **Catalog Epoch Counter** | `spiko:cache:product-catalog:epoch` | Persistent counter | Atomic O(1) `INCR` on product create, NAV update, or status update |
| **Catalog Page Listing** | `spiko:cache:product-catalog:list:v{epoch}:{type\|ALL}:{status\|ALL}:{page}:{size}` | `60s` (`CACHE_PRODUCT_CATALOG`) | Superseded immediately in O(1) when catalog epoch increments (old keys expire naturally via TTL) |
| **Price History Epoch Counter** | `spiko:cache:product-prices:epoch:{productId}` | Persistent counter | Atomic O(1) `INCR` on product NAV/status update |
| **Price History Page** | `spiko:cache:product-prices:list:v{priceEpoch}:{productId}:{page}:{size}` | `30s` (`CACHE_PRODUCT_PRICES`) | Superseded immediately in O(1) when product price epoch increments |

### 4.2 Design Guarantees

1. **Zero `KEYS` / `SCAN` Commands**: Every invalidation runs in strict O(1) time using `DEL` (single item key) and `INCR` (epoch rotation). Redis's single-threaded event loop is never blocked by wildcard scans regardless of page/filter cardinality.
2. **Pre-Read Epoch Capture (Stale-Fill Race Prevention)**: `ProductService.listProducts` and `ProductService.getPriceHistory` capture the current epoch (`captureCatalogEpoch()` / `capturePriceHistoryEpoch(productId)`) **before** reading Redis and **before** querying PostgreSQL, then pass that exact captured epoch into `get*` and `put*`. If a concurrent writer commits and runs `afterCommit()` `INCR` between the reader's DB select and `put*`, the stale snapshot lands harmlessly under the superseded old epoch key (expiring naturally via TTL) and never pollutes the new epoch. If epoch capture fails (`null`), both cache read and write are bypassed for that request.
   - **Bounded Item-Key Window**: The single-item detail key (`spiko:cache:product-catalog:item:{productId}`) uses direct `DEL` without an epoch suffix, so a concurrent cache-miss read racing with a writer's `DEL` has a bounded stale-repopulation window of at most `60s` (its TTL).
3. **Post-Commit Deferral (`afterCommit()`)**: When `TransactionSynchronizationManager.isSynchronizationActive()` is `true`, `evictCatalog()` and `evictProductAndPrices(productId)` register a `TransactionSynchronization` callback so `DEL` and `INCR` execute **only inside `afterCommit()`**.
   - Prevents concurrent readers from repopulating Redis with pre-commit stale data while the DB transaction is still open.
   - Guarantees rolled-back transactions (`afterCompletion(STATUS_ROLLED_BACK)`) perform **zero** Redis evictions.
   - Outside a transaction (e.g., direct unit calls without synchronization), invalidations execute immediately.
4. **Jackson 3 Safe Flat DTOs**: All cached payloads (`RedisProductCacheAdapter` and `ProductService.CachedCreatedProductReceipt` for idempotency) use flat primitive types (`UUID`, `String`, `BigDecimal`, `Int`, `Long`, `Instant`, `Boolean`, `List`) with public constructors — avoiding `Money`, `@JvmInline value class` (`ProductId`), or custom wrapper deserialization hazards while preserving exact `BigDecimal` scale-8 / scale-4 precision.
5. **Fail-Open Outage & Schema-Drift Resilience**: Every Redis read (including both JSON deserialization **and** `.toDomain()` mapping inside `readCached`), write, `DEL`, and `INCR` catches `DataAccessException`, `tools.jackson.core.JacksonException`, `IllegalArgumentException` (e.g., unknown enum constants during rolling deployments), and `DomainException` (domain invariant failures on stale/corrupted payloads), logs a warning, and returns `null` (cache miss) or no-ops (write/evict). Corrupted payloads or Redis outages degrade cleanly to PostgreSQL 17 with zero HTTP `500` errors.

### 4.3 Read-Through & Post-Commit Invalidation Sequence

```mermaid
sequenceDiagram
    participant Reader as Investor Read Request
    participant Admin as Admin Mutation Request
    participant Svc as ProductService (@Transactional)
    participant Cache as RedisProductCacheAdapter
    participant PG as PostgreSQL 17 (V4 + V6)
    participant Redis as Redis 7

    Note over Admin,Redis: Write Path — Post-Commit Epoch Invalidation
    Admin->>Svc: updateNavPrice(productId, newNav, expectedVersion)
    Svc->>PG: saveAndFlush(product) + INSERT product_price_history + INSERT outbox_events
    Svc->>Cache: evictProductAndPrices(productId)
    Note over Cache: Transaction synchronization active -> defer to afterCommit()
    PG-->>Svc: COMMIT succeeds
    Cache->>Redis: DEL spiko:cache:product-catalog:item:{productId}
    Cache->>Redis: INCR spiko:cache:product-catalog:epoch (O(1))
    Cache->>Redis: INCR spiko:cache:product-prices:epoch:{productId} (O(1))
    Note over Redis: Zero KEYS/SCAN; old v{n-1} pages expire naturally (60s / 30s TTL)

    Note over Reader,Redis: Read Path — Pre-Read Epoch Capture & Fail-Open Safety
    Reader->>Svc: listProducts(query)
    Svc->>Cache: captureCatalogEpoch()
    Cache->>Redis: GET spiko:cache:product-catalog:epoch
    Redis-->>Cache: epoch (or null on DataAccessException)
    alt epoch != null
        Svc->>Cache: getProductPage(query, epoch)
        Cache->>Redis: GET list:v{epoch}:...
    end
    alt Redis healthy & cache hit & valid domain mapping
        Redis-->>Cache: Flat JSON DTO -> toDomain()
        Cache-->>Svc: ProductPage (reconstructed domain)
    else Cache miss OR DataAccessException / JacksonException / IllegalArgumentException / DomainException
        Redis-->>Cache: nil (or outage / drift warning logged)
        Cache-->>Svc: null
        Svc->>PG: findFiltered(...) ordered by code ASC
        PG-->>Svc: ProductPage
        alt epoch != null
            Svc->>Cache: putProductPage(query, page, epoch)
            Note over Cache: Writes strictly under pre-read epoch (never re-reads)
            Cache->>Redis: SETEX list:v{epoch}:... 60s JSON (errors swallowed)
        end
    end
    Svc-->>Reader: 200 OK (plain-string BigDecimal JSON)
```

---

## 5. Optimistic Locking & Concurrent NAV Update Flow

Administrative updates (`PATCH /api/v1/admin/products/{id}/price` and `PATCH /api/v1/admin/products/{id}/status`) protect against lost updates using **two-layer optimistic locking**:

1. **Application Pre-Check (`expectedVersion`)**: `ProductService.requireExistingForUpdate` loads the product and compares `existing.version != command.expectedVersion`, immediately throwing `ConcurrentModificationException` (`409 CONCURRENT_MODIFICATION`, `retryable: true`) before computing domain mutations or issuing writes.
2. **Database Race Protection (`@Version` + `saveAndFlush`)**: If two concurrent admin requests pass the pre-check simultaneously with the same `expectedVersion`, `ProductPersistenceAdapter.updateWithPricePoint` calls `saveAndFlush(InvestmentProductJpaEntity.fromDomain(product, isNew = false))` **FIRST**. Hibernate executes `UPDATE investment_products SET ..., version = version + 1 WHERE id = ? AND version = ?`:
   - The winning transaction increments `version`, appends the new `product_price_history` row, publishes the `ProductNavUpdated` outbox event, commits, and invalidates Redis inside `afterCommit()`.
   - The losing transaction affects `0` rows, Hibernate throws `ObjectOptimisticLockingFailureException` **before** inserting any `product_price_history` or `outbox_events` row, PostgreSQL rolls back cleanly, `afterCommit()` never fires (no spurious cache eviction), and `GlobalExceptionHandler` maps the failure to `409 CONCURRENT_MODIFICATION` (`retryable: true`).

```mermaid
sequenceDiagram
    participant A1 as Admin 1 (PATCH /price, v0)
    participant A2 as Admin 2 (PATCH /price, v0)
    participant Svc as ProductService (@Transactional)
    participant Repo as ProductPersistenceAdapter
    participant PG as PostgreSQL 17
    participant Cache as RedisProductCacheAdapter

    par Two Admins Read version = 0 Concurrently
        A1->>Svc: updateNavPrice(id, 101.00, expectedVersion=0)
        Svc->>Repo: findById(id)
        Repo->>PG: SELECT * FROM investment_products WHERE id=?
        PG-->>Svc: version = 0 (pre-check passes)
    and
        A2->>Svc: updateNavPrice(id, 102.00, expectedVersion=0)
        Svc->>Repo: findById(id)
        Repo->>PG: SELECT * FROM investment_products WHERE id=?
        PG-->>Svc: version = 0 (pre-check passes)
    end

    A1->>Repo: updateWithPricePoint(nav=101.00, pricePoint)
    Repo->>PG: saveAndFlush: UPDATE ... SET current_nav=101.00, version=1 WHERE id=? AND version=0
    PG-->>Repo: 1 row updated (version now 1)
    Repo->>PG: INSERT INTO product_price_history (101.00)
    Svc->>PG: INSERT INTO outbox_events (ProductNavUpdated, v1)
    Svc->>Cache: register afterCommit() eviction
    PG-->>A1: COMMIT -> afterCommit() DEL + INCR -> 200 OK (version: 1)

    A2->>Repo: updateWithPricePoint(nav=102.00, pricePoint)
    Repo->>PG: saveAndFlush: UPDATE ... SET current_nav=102.00, version=1 WHERE id=? AND version=0
    PG-->>Repo: 0 rows updated!
    Note over Repo,PG: ObjectOptimisticLockingFailureException BEFORE price history or outbox insert
    PG-->>Svc: ROLLBACK (0 stale history rows, 0 stale outbox rows, 0 Redis evictions)
    Svc-->>A2: 409 CONCURRENT_MODIFICATION (retryable: true)
```

> **Create Ordering Guarantee**: Similarly, `ProductPersistenceAdapter.create` calls `saveAndFlush` on `investment_products` **before** inserting the initial `product_price_history` row so FK constraints always succeed under `hibernate.order_inserts: true`, mapping any unique `code` race (`DataIntegrityViolationException`) cleanly to `409 RESOURCE_ALREADY_EXISTS`.

---

## 6. REST API Reference, RBAC Matrix & Validation Bounds

### 6.1 Endpoints & RBAC Matrix

All endpoints require a valid RS256 Bearer JWT verified by `SecurityConfig` and enforce defense-in-depth `@PreAuthorize` annotations. Administrative mutations extract `actorId` strictly from `@CurrentUser currentUser: AuthenticatedUser` (`jwt.sub`).

| Method & Path | Allowed Roles | `INVESTOR` | `AUDITOR` | `ADMIN` | Unauth | Request Params / Headers / Body | Success Response | Error Codes |
| :--- | :--- | :---: | :---: | :---: | :---: | :--- | :--- | :--- |
| `GET /api/v1/products` | Any authenticated | `200` | `200` | `200` | `401` | `productType` (optional), `status` (default `ACTIVE`), `page` (default `0`), `size` (default `20`, max `100`) | `200 OK` `ApiResponse<PageResponse<ProductResponse>>` | `400 INVALID_PARAMETER` / `VALIDATION_FAILED`, `401 UNAUTHORIZED` |
| `GET /api/v1/products/{id}` | Any authenticated | `200` | `200` | `200` | `401` | Path `id: UUID` | `200 OK` `ApiResponse<ProductResponse>` | `400 INVALID_PARAMETER`, `401 UNAUTHORIZED`, `404 RESOURCE_NOT_FOUND` |
| `GET /api/v1/products/{id}/prices` | Any authenticated | `200` | `200` | `200` | `401` | Path `id: UUID`, `page` (default `0`), `size` (default `20`, max `100`) | `200 OK` `ApiResponse<PageResponse<ProductPricePointResponse>>` | `400 INVALID_PARAMETER` / `VALIDATION_FAILED`, `401 UNAUTHORIZED`, `404 RESOURCE_NOT_FOUND` |
| `GET /api/v1/admin/products` | `ADMIN` only | `403` | `403` | `200` | `401` | `productType` (optional), `status` (default `null` = all statuses including `SUSPENDED`), `page` (`0`), `size` (`20`, max `100`) | `200 OK` `ApiResponse<PageResponse<ProductResponse>>` | `400 INVALID_PARAMETER` / `VALIDATION_FAILED`, `401 UNAUTHORIZED`, `403 FORBIDDEN` |
| `POST /api/v1/admin/products` | `ADMIN` only | `403` | `403` | `201` | `401` | Optional header `Idempotency-Key` (1..64 chars when sent); body `CreateProductRequest` | `201 Created` `ApiResponse<ProductResponse>` (`Idempotency-Replayed: true` on replay) | `400 VALIDATION_FAILED` / `MISSING_REQUIRED_HEADER` (blank key) / `MALFORMED_REQUEST_BODY`, `401`, `403`, `409 RESOURCE_ALREADY_EXISTS` / `CONCURRENT_MODIFICATION`, `422 IDEMPOTENCY_KEY_CONFLICT` / `INVALID_AMOUNT` / `CURRENCY_MISMATCH` |
| `PATCH /api/v1/admin/products/{id}/price` | `ADMIN` only | `403` | `403` | `200` | `401` | Path `id: UUID`; body `UpdateProductNavRequest` (`navPrice`, `expectedVersion`) | `200 OK` `ApiResponse<ProductResponse>` | `400 VALIDATION_FAILED` / `INVALID_PARAMETER` / `MALFORMED_REQUEST_BODY`, `401`, `403`, `404 RESOURCE_NOT_FOUND`, `409 CONCURRENT_MODIFICATION` (`retryable: true`), `422 INVALID_AMOUNT` |
| `PATCH /api/v1/admin/products/{id}/status` | `ADMIN` only | `403` | `403` | `200` | `401` | Path `id: UUID`; body `UpdateProductStatusRequest` (`status`, `expectedVersion`) | `200 OK` `ApiResponse<ProductResponse>` | `400 VALIDATION_FAILED` / `INVALID_PARAMETER` / `MALFORMED_REQUEST_BODY`, `401`, `403`, `404 RESOURCE_NOT_FOUND`, `409 CONCURRENT_MODIFICATION` (`retryable: true`) |

### 6.2 DTO Validation Bounds

| Request DTO | Field | Type | Validation Constraints |
| :--- | :--- | :--- | :--- |
| `CreateProductRequest` | `code` | `String?` | `@NotBlank`, `@Size(min = 2, max = 64)`, `@Pattern(regexp = "^[A-Za-z0-9][A-Za-z0-9_-]*$")` (normalized to uppercase in domain) |
| `CreateProductRequest` | `name` | `String?` | `@NotBlank`, `@Size(min = 2, max = 255)` |
| `CreateProductRequest` | `productType` | `ProductType?` | `@NotNull` (`MUTUAL_FUND`, `BOND`, `EQUITY`, `MONEY_MARKET`, `GOLD`) |
| `CreateProductRequest` | `currency` | `String` | Default `"USD"`, `@Pattern(regexp = "^[A-Za-z]{3}$")` |
| `CreateProductRequest` | `currentNav` | `BigDecimal?` | `@NotNull`, `@DecimalMin(value = "0.00000001", inclusive = true)`, `@Digits(integer = 11, fraction = 8)` |
| `CreateProductRequest` | `minInvestmentAmount` | `BigDecimal?` | `@NotNull`, `@DecimalMin(value = "0.0001", inclusive = true)`, `@Digits(integer = 15, fraction = 4)` |
| `CreateProductRequest` | `feeBps` | `Int?` | `@NotNull`, `@Min(0)`, `@Max(10000)` |
| `UpdateProductNavRequest` | `navPrice` | `BigDecimal?` | `@NotNull`, `@DecimalMin(value = "0.00000001", inclusive = true)`, `@Digits(integer = 11, fraction = 8)` |
| `UpdateProductNavRequest` | `expectedVersion` | `Long?` | `@NotNull`, `@Min(0)` |
| `UpdateProductStatusRequest` | `status` | `ProductStatus?` | `@NotNull` (`ACTIVE` or `SUSPENDED`) |
| `UpdateProductStatusRequest` | `expectedVersion` | `Long?` | `@NotNull`, `@Min(0)` |
| Header (optional) | `Idempotency-Key` | `String?` | When provided: trimmed length `1..64` (`IdempotencyService.validateKey`). Blank/empty triggers `400 MISSING_REQUIRED_HEADER`; length `> 64` triggers `400 VALIDATION_FAILED`. |

> **Pagination Envelope Consistency**: All three list endpoints populate pagination metadata in **both** `data.pagination` (`PageResponse`) and `meta.pagination` (`ApiMeta`), matching the Phase 5 `LedgerController` contract.

### 6.3 Sample `201 Created` Response (`POST /api/v1/admin/products`)

```json
{
  "success": true,
  "data": {
    "id": "01a25b44-9f12-7c01-a123-7e8b4d1100aa",
    "code": "SPIKO-TECH-USD",
    "name": "Spiko US Technology Index Fund",
    "productType": "EQUITY",
    "currency": "USD",
    "currentNav": "150.25000000",
    "minInvestmentAmount": "100.0000",
    "feeBps": 20,
    "status": "ACTIVE",
    "version": 0,
    "updatedAt": "2026-12-31T09:55:00.000Z"
  },
  "error": null,
  "meta": {
    "timestamp": "2026-12-31T09:55:00.042Z",
    "requestId": "req-01a25b44-...",
    "traceId": "4f89ab12c34d5e6f708192a3b4c5d6e7",
    "pagination": null
  }
}
```

### 6.4 Observability, Outbox & Audit Instrumentation

| Signal | Identifiers | Emitted By |
| :--- | :--- | :--- |
| **Micrometer Observations (`@Observed`)** | `spiko.product.{list,get,get-batch,price-history,create,update-nav,update-status}` | `ProductService` |
| **Transactional Outbox (`INVESTMENT_PRODUCT`)** | `ProductCreated`, `ProductNavUpdated`, `ProductStatusUpdated` | `ProductService` via `OutboxEventPublisher.publish` |
| **Structured Audit Events (`AuditLogger`)** | `PRODUCT_CREATED`, `PRODUCT_NAV_UPDATED`, `PRODUCT_STATUS_UPDATED` (`outcome = "success"`) | `ProductService` |
| **Idempotency Replay Metric** | `spiko_idempotency_replays_total` (`operation = "admin_product_create"`) | `IdempotencyService` |

---

## 7. Phase 7 Integration Seam Guide (`order` & `portfolio`)

Phase 7 modules must interact with `product` strictly through its inbound port (`GetProductUseCase`) and pure domain model (`InvestmentProduct`), preserving the acyclic hexagonal dependency graph enforced by `ArchitectureRulesTest`:

```text
order / portfolio  --->  product.application.port.in (GetProductUseCase)
                   --->  product.domain (InvestmentProduct, ProductStatus, ProductType)
```

### 7.1 Zero-N+1 Portfolio Valuation: `GetProductUseCase.getProductsByIds`

```kotlin
fun getProductsByIds(productIds: Collection<ProductId>): Map<ProductId, InvestmentProduct>
```

- **Purpose**: Batch-loads all `InvestmentProduct` aggregates needed to mark-to-market an investor's portfolio holdings in a **single SQL `IN (...)` query** instead of N+1 `getProduct(id)` calls.
- **Behavior**:
  - Empty input short-circuits immediately to `emptyMap()` with **zero** database queries.
  - Deduplicates IDs (`productIds.toSet()` / `.distinct()`).
  - Returns a `Map<ProductId, InvestmentProduct>` keyed by `ProductId` for O(1) lookup per holding row.
  - Bypasses per-item Redis round-trips to guarantee consistent point-in-time snapshot pricing across all holdings within the valuation query.

### 7.2 Buy/Sell Tradability Guard: `InvestmentProduct.requireTradable()`

```kotlin
val product = getProductUseCase.getProduct(command.productId)
product.requireTradable()
```

- **Rule**: Fails immediately if `product.status != ProductStatus.ACTIVE` (e.g., `SUSPENDED`).
- **Exception**: `ProductNotTradableException` -> HTTP `422 PRODUCT_NOT_TRADABLE` (`retryable: false`, `details: [ErrorDetail(field = "status", reason = "Product status is SUSPENDED")]`).
- **Order-Execution Benefit**: Prevents orders from executing against halted funds while keeping `product` decoupled from `order` and `account` locking logic.

### 7.3 Minimum Investment & Currency Guard: `InvestmentProduct.requireMinimumInvestment(amount: Money)`

```kotlin
product.requireMinimumInvestment(command.grossAmount)
```

- **Rule**:
  1. Calls `minInvestmentAmount.requireSameCurrency(amount)` -> throws `CurrencyMismatchException` (`422 CURRENCY_MISMATCH`) if currencies differ.
  2. Checks `amount >= minInvestmentAmount` -> throws `BelowMinimumAmountException` (`422 BELOW_MINIMUM_AMOUNT`, `field: "amount"`) if the order falls below the product minimum.
- **Example**: Submitting `$5.0000 USD` for `SPIKO-MMF-USD` (`min_investment_amount = 10.0000 USD`) raises `422 BELOW_MINIMUM_AMOUNT` before any cash lock or ledger posting occurs.

### 7.4 Recommended Phase 7 Buy Execution Sequence

1. Fetch product via `getProductUseCase.getProduct(productId)` (`404 RESOURCE_NOT_FOUND` if missing).
2. Guard tradability via `product.requireTradable()` (`422 PRODUCT_NOT_TRADABLE`).
3. Guard currency and minimum investment via `product.requireMinimumInvestment(grossAmount)` (`422 CURRENCY_MISMATCH` / `422 BELOW_MINIMUM_AMOUNT`).
4. Calculate fee and buy units exclusively via `FinancialRounding.calculateFee(grossAmount.amount, product.feeBps)` and `FinancialRounding.calculateBuyUnits(grossAmount.amount, product.currentNav)` (truncating units to scale `8`, `DOWN`).
5. Acquire pessimistic row locks in canonical order using `CanonicalLockOrder.lockAccountsThenHoldings(...)` (shared kernel seam from Phase 5) and post balanced double-entry ledger entries.
