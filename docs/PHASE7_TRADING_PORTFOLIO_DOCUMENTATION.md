# `spiko-fin` — Phase 7 Documentation: Trading Engine (`order`) & Portfolio Analytics (`portfolio`)

> **Scope**: Pure hexagonal order execution engine (`com.spiko.fin.order`), real-time portfolio analytics & weighted-average cost basis (`com.spiko.fin.portfolio`), additive cash trade settlement seam (`com.spiko.fin.account.application.port.in.TradeCashSettlementPort`), 3-leg/2-leg balanced double-entry ledger postings, canonical lock ordering (`cash_accounts` -> `portfolio_holdings`), race-safe first-buy initialization, transactional idempotency & outbox events (`V5`, `V6`), and RBAC/BOLA-protected REST APIs.

---

## 1. Hexagonal Module Architecture & Cross-Module Seams

Phase 7 preserves strict Hexagonal boundaries enforced automatically by `ArchitectureRulesTest`:

- **Zero production modifications** to `auth/**`, `product/**`, `SecurityConfig.kt`, `RateLimitingFilter.kt`, `FintechMetrics.kt`, `ErrorCode.kt`, or `DomainException.kt`.
- **Domain Purity**: `com.spiko.fin.order.domain` and `com.spiko.fin.portfolio.domain` are 100% pure Kotlin with zero `org.springframework`, `jakarta.persistence`, `org.hibernate`, Jackson, or Redis imports.
- **Centralized Rounding**: Zero `RoundingMode`, `BigDecimal.setScale`, `Double`, or `Float` appear anywhere in `order`, `portfolio`, or `CashTradeSettlementService`. All rounding routes exclusively through `FinancialRounding`.
- **Additive `account` Seam**: `TradeCashSettlementPort` (`account.application.port.in`) + `CashTradeSettlementService` (`account.application.service`) allow `order` to settle BUY/SELL cash legs using canonical `PESSIMISTIC_WRITE` row locks without exposing `account.application.port.out` internals or modifying `CashAccountService`.

```mermaid
flowchart LR
    Client["Web / Mobile / Postman"]

    subgraph OrderMod["order Module (Hexagonal)"]
        OrderCtrl["OrderController (/api/v1/orders)"]
        OrderExec["OrderExecutionService"]
        OrderQuery["OrderQueryService"]
        OrderDom["InvestmentOrder, OrderQuote, PricingCalculator"]
        OrderRepo["OrderPersistenceAdapter (V5)"]
    end

    subgraph PortfolioMod["portfolio Module (Hexagonal)"]
        PortCtrl["PortfolioController (/api/v1/portfolio)"]
        PortSvc["PortfolioService"]
        PortDom["PortfolioHolding, PortfolioSummary"]
        PortRepo["HoldingPersistenceAdapter (V5)"]
    end

    subgraph AccountMod["account Module (Additive Seam)"]
        SettlePort["TradeCashSettlementPort (port/in)"]
        BalPort["GetAccountBalanceUseCase (port/in)"]
        SettleSvc["CashTradeSettlementService"]
    end

    subgraph ProductMod["product Module (Unchanged)"]
        GetProd["GetProductUseCase (port/in)"]
        ProdDom["InvestmentProduct (domain)"]
    end

    subgraph LedgerMod["ledger Module (Unchanged)"]
        PostLedger["PostLedgerTransactionUseCase (port/in)"]
    end

    Client --> OrderCtrl
    Client --> PortCtrl
    OrderCtrl --> OrderExec
    OrderCtrl --> OrderQuery
    PortCtrl --> PortSvc

    OrderExec --> OrderDom
    OrderExec --> OrderRepo
    OrderExec -- "port/in + domain" --> GetProd
    OrderExec -- "requireTradable / requireMinimumInvestment" --> ProdDom
    OrderExec -- "Lock Step 1: cash_accounts" --> SettlePort
    OrderExec -- "Lock Step 2: portfolio_holdings" --> PortSvc
    OrderExec -- "3-leg / 2-leg balanced post" --> PostLedger

    OrderQuery -- "getProductsByIds (zero N+1)" --> GetProd
    PortSvc -- "getProductsByIds (zero N+1)" --> GetProd
    PortSvc --> BalPort
    PortSvc --> PortDom
    PortSvc --> PortRepo

    SettlePort -. "implemented by" .-> SettleSvc
```

---

## 2. Double-Entry Accounting Legs (3-Leg Standard + 2-Leg Zero-Fee)

Every `cash_accounts` row uses the credit-normal invariant verified by `ReconciliationService` (`SUM(CREDIT) - SUM(DEBIT) == cash_accounts.balance`), and Flyway `V2` enforces `ledger_entries.amount > 0`:

| Operation | `USER_CASH` | `SYSTEM_INVESTMENT_POOL` | `SYSTEM_FEE_REVENUE` | Net Zero-Sum |
| :--- | :--- | :--- | :--- | :--- |
| **BUY (`feeAmount > 0`, 3 legs)** | `DEBIT` `netAmount` (`gross + fee`) | `CREDIT` `grossAmount` | `CREDIT` `feeAmount` | `net == gross + fee` |
| **BUY (`feeAmount == 0`, 2 legs)** | `DEBIT` `netAmount` (`gross`) | `CREDIT` `grossAmount` | *(omitted — avoids `amount = 0` check violation)* | `gross == gross` |
| **SELL (`feeAmount > 0`, 3 legs)** | `CREDIT` `netAmount` (`gross - fee`) | `DEBIT` `grossAmount` | `CREDIT` `feeAmount` | `gross == (gross - fee) + fee` |
| **SELL (`feeAmount == 0`, 2 legs)** | `CREDIT` `netAmount` (`gross`) | `DEBIT` `grossAmount` | *(omitted)* | `gross == gross` |

- `ledger_transactions.reference_type` = `BUY` or `SELL`; `reference_id` = `investment_orders.id`.
- `LedgerPostingService.post(...)` calls `saveAndFlush` on `ledger_transactions` before `OrderPersistenceAdapter` persists `investment_orders` (FK safety under `hibernate.order_inserts: true`).
- `SYSTEM_INVESTMENT_POOL` has `allowsNegativeBalance = true`, accommodating profitable redemptions exceeding historical pool inflows.

---

## 3. Canonical Lock Ordering, First-Buy Race Safety & Atomicity

Every `BUY` and `SELL` runs inside **one single ACID transaction** (`@Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = [Throwable::class])`):

1. **Idempotency Claim**: `IdempotencyService.execute` (`INSERT ... ON CONFLICT DO NOTHING` on `(user_id, idempotency_key)` with canonical SHA-256 hash, flat `CachedOrderReceipt` JSON, `responseStatus = 201`).
2. **Product Lookup & Guards**: `GetProductUseCase.getProduct(productId)` -> `requireTradable()` (`422 PRODUCT_NOT_TRADABLE`) -> for Buy: `requireMinimumInvestment(grossAmount)` (`422 CURRENCY_MISMATCH` / `422 BELOW_MINIMUM_AMOUNT`) -> `PricingCalculator`.
3. **Lock Step 1 — `cash_accounts` (`account_id ASC`)**: `CashTradeSettlementService` resolves scalar IDs (avoiding Hibernate L1 stale reads), orders them via `CanonicalLockOrder.orderAccountIds(...)`, applies `PostgresLockTimeout.apply(entityManager)` (`5000ms`), and locks via `SELECT ... ORDER BY a.id ASC FOR UPDATE`.
4. **Lock Step 2 — `portfolio_holdings` (`(user_id, product_id) ASC`)**:
   - **BUY (First-Buy Race Safety)**: `HoldingPersistenceAdapter.ensureRowExistsAndLock` executes `PostgresLockTimeout.apply(entityManager)`, native `INSERT INTO portfolio_holdings (..., 0, 0, 0, 0, 0, NOW()) ON CONFLICT (user_id, product_id) DO NOTHING`, then `SELECT ... FOR UPDATE` on the committed/created row — eliminating `uq_portfolio_holdings_user_product` races.
   - **SELL**: Direct `SELECT ... FOR UPDATE`. Missing row or `soldUnits > units` throws `422 INSUFFICIENT_HOLDINGS`, atomically rolling back Step 1 cash changes and the idempotency claim.
5. **Balanced Ledger Posting**: `PostLedgerTransactionUseCase.post(...)` (`Propagation.MANDATORY`).
6. **Persist `InvestmentOrder`**: Immutable row inserted into `investment_orders` (`status = EXECUTED`, `ledger_tx_id = ledgerTx.id`).
7. **Transactional Outbox & Observability**: `BuyOrderExecuted` / `SellOrderExecuted` written to `outbox_events`, structured `AuditLogger` entry (`ORDER_BUY` / `ORDER_SELL`), and `FintechMetrics.recordOrder(...)`.

```mermaid
sequenceDiagram
    participant T1 as Thread 1 (BUY $100)
    participant T2 as Thread 2 (BUY $100)
    participant PG as PostgreSQL 17

    T1->>PG: BEGIN TX + Claim idempotency key K1
    T2->>PG: BEGIN TX + Claim idempotency key K2
    T1->>PG: Lock Step 1: SELECT cash_accounts ORDER BY id ASC FOR UPDATE (5s timeout)
    T2->>PG: Lock Step 1: BLOCKS on cash_accounts FOR UPDATE
    T1->>PG: Lock Step 2: INSERT portfolio_holdings ON CONFLICT DO NOTHING + SELECT FOR UPDATE
    T1->>PG: Update cash, holding, ledger (3-leg/2-leg), order, outbox, complete K1
    T1->>PG: COMMIT (releases locks)
    PG-->>T2: Acquires locks with fresh committed balance & holding row
    T2->>PG: Validate balance & execute OR rollback 422 INSUFFICIENT_FUNDS
```

---

## 4. Pricing, Weighted-Average Cost Basis & Portfolio Analytics Math

| Formula | Policy / Implementation | Scale & Rounding |
| :--- | :--- | :--- |
| **Buy Units** | `FinancialRounding.calculateBuyUnits(grossAmount, executedNav)` | Scale `8`, `DOWN` (truncate; rejects `0`) |
| **Order Fee** | `FinancialRounding.calculateFee(grossAmount, feeBps)` | Scale `4`, `HALF_EVEN` |
| **Buy Net Cash Debit** | `grossAmount + feeAmount` | Scale `4`, `HALF_EVEN` |
| **Sell Gross Proceeds** | `units * executedNav` | Scale `4`, `HALF_EVEN` |
| **Sell Net Cash Credit** | `grossAmount - feeAmount` (must remain `> 0`) | Scale `4`, `HALF_EVEN` |
| **Buy Cost Basis (All-In Net)** | `totalCostBasis += netAmount`; `avgCostBasis = totalCostBasis / newUnits` | `DECIMAL128` -> scale `8`, `HALF_EVEN` |
| **Partial Sell** | `costRemoved = min(avgCostBasis * soldUnits, totalCostBasis)`; `avgCostBasis` unchanged; `realizedPnl += netProceeds - costRemoved` | Scale `4`, `HALF_EVEN` |
| **Full Sell (`remainingUnits == 0`)** | `costRemoved = totalCostBasis`; `totalCostBasis = 0.0000`; `avgCostBasis = 0.00000000`; `realizedPnl += netProceeds - costRemoved` | Exact round-trip conservation |
| **Holding Market Value** | `units * product.currentNav` | Scale `4`, `HALF_EVEN` |
| **Unrealized P&L & %** | `marketValue - totalCostBasis`; `(unrealizedPnl / totalCostBasis) * 100` (`0.0000` if cost is `0`) | Scale `4`, `HALF_EVEN` |
| **Total Net Worth** | `cashBalance + totalMarketValue` | Scale `4`, `HALF_EVEN` |
| **Total Realized P&L** | Sum of `realizedPnl` across **all** holding rows (including closed `units == 0` positions) | Scale `4`, `HALF_EVEN` |
| **Asset Allocation %** | Active holdings grouped by `ProductType`, `(typeMarketValue / totalMarketValue) * 100` | Scale `4`, `HALF_EVEN` |

### 4.1 Proportional Partial-Sell Rounding Drift & Full-Sell Residual Zeroing

- **Partial Sells (`remainingUnits > 0`)**: `PortfolioHolding.applySell(...)` computes `costBasisRemoved = roundMoney(avgCostBasis * soldUnits)` via `Money.of(..., currency)` (`HALF_EVEN`, scale `4`), capped at the remaining `totalCostBasis`, while keeping `avgCostBasis` (scale `8`) unchanged.
- **Bounded Sub-Cent Residual Edge Case**: Because each partial redemption rounds `costBasisRemoved` independently to scale `4` (`0.0001`), repeated partial sells on fractional positions can accumulate a bounded sub-cent rounding residual (positive or negative) between the sum of rounded partial deductions and the original unrounded cost basis.
- **Full Redemption (`remainingUnits == 0`)**: To guarantee **zero lifecycle penny drift**, closing a position removes the **exact remaining `totalCostBasis`**, sets `totalCostBasis = 0.0000`, and resets `avgCostBasis = 0.00000000`, reconciling any residual directly into the final trade's `realizedPnl` (`sellProceeds - costBasisRemoved`).
- **Database Enforcement (`V7`, Phase 8)**: Flyway migration `V7` reinforces this domain invariant at the PostgreSQL layer with an explicit `CHECK` constraint enforcing `units > 0 OR (avg_cost_basis = 0 AND total_cost_basis = 0)` and adds an explicit `currency VARCHAR(3)` column on `portfolio_holdings`.

---

## 5. REST API Reference & RBAC Matrix

All routes require a verified RS256 Bearer JWT with `ROLE_INVESTOR` (`ADMIN` and `AUDITOR` receive `403 FORBIDDEN`; unauthenticated requests receive `401 UNAUTHORIZED`). All `userId` ownership scoping is derived strictly from `@CurrentUser` (`jwt.sub`).

| Method & Path | Headers / Query Params | Request DTO & Bounds | Success Response (`ApiResponse<T>`) |
| :--- | :--- | :--- | :--- |
| `POST /api/v1/orders/buy` | **Required** `Idempotency-Key` (1..64) | `productId: UUID`, `amount >= 0.0001` (`@Digits(15,4)`), `currency?` (`^[A-Za-z]{3}$`) | `201 Created` `OrderExecutionResponse` (+ `Idempotency-Replayed: true` on replay) |
| `POST /api/v1/orders/sell` | **Required** `Idempotency-Key` (1..64) | `productId: UUID`, `units >= 0.00000001` (`@Digits(11,8)`) | `201 Created` `OrderExecutionResponse` (includes `realizedPnl`) |
| `GET /api/v1/orders` | `side?`, `productId?`, `page=0`, `size=20` (max `100`) | — | `200 OK` `PageResponse<OrderHistoryItemResponse>` (`pagination` in `data` & `meta`) |
| `GET /api/v1/orders/{orderId}` | Path `orderId: UUID` | — | `200 OK` `OrderHistoryItemResponse` (`404` if missing or owned by another user) |
| `GET /api/v1/portfolio` | `currency=USD` | — | `200 OK` `PortfolioSummaryResponse` (active `holdings`, `allocationByProductType`, totals) |
| `GET /api/v1/portfolio/holdings/{productId}` | Path `productId: UUID` | — | `200 OK` `HoldingValuationResponse` (includes closed positions with retained `realizedPnl`) |

---

## 6. Observability, Outbox & Audit Signals

| Signal | Identifiers | Source |
| :--- | :--- | :--- |
| **Micrometer Spans (`@Observed`)** | `spiko.account.{settle-buy,settle-sell}`, `spiko.portfolio.{summary,holding,apply-buy,apply-sell}`, `spiko.order.{buy,sell,list,get}` | `CashTradeSettlementService`, `PortfolioService`, `OrderExecutionService`, `OrderQueryService` |
| **Transactional Outbox (`INVESTMENT_ORDER`)** | `BuyOrderExecuted`, `SellOrderExecuted` | `OrderExecutionService` |
| **Structured Audit Events** | `ORDER_BUY`, `ORDER_SELL` (`success` / `failure`) | `AuditLogger` |
| **Business Metrics** | `spiko_orders_total`, `spiko_order_volume_usd`, `spiko_idempotency_replays_total` (`order_buy` / `order_sell`) | `FintechMetrics` |
| **Rate Limit Bucket** | `orders` bucket on `/api/v1/orders/` | `RateLimitingFilter` (existing) |

---

## 7. Verification Snapshot

- **Build & Automated Gates (`.\scripts\pre-pr-review.ps1` / `./gradlew clean check jacocoTestReport jacocoTestCoverageVerification bootJar`)**: Passed (Ktlint `0`, Detekt `0`, ArchUnit `6/6`, JUnit 5, Testcontainers, JaCoCo `>= 90%`, `bootJar`, Stage B 4-Pillar review: `0` Critical / `0` High / `0` blocking Medium remaining).
- **Tests**: `288/288` passed (`0` failed, `0` skipped) — ArchUnit (`6`), Unit (`187`), WebMvc Slice (`58`), Testcontainers Integration (`37`).
  - Phase 7 suites (`53` tests): `CashTradeSettlementServiceTest` (`6`), `PortfolioHoldingDomainTest` (`7`), `PortfolioServiceTest` (`5`), `PricingCalculatorTest` (`11`), `InvestmentOrderDomainTest` (`2`), `OrderExecutionServiceTest` (`5`), `OrderQueryServiceTest` (`3`), `OrderControllerWebMvcTest` (`6`), `PortfolioControllerWebMvcTest` (`3`), `TradingAndPortfolioIntegrationTest` (`2`), `TradingConcurrencyAndAtomicityIntegrationTest` (`3`).
- **JaCoCo Line Coverage**:
  - `order/domain`: `97.1%` (`100/103`)
  - `order/application/service`: `99.1%` (`347/350`)
  - `order/application/port/in`: `97.5%` (`39/40`)
  - `order/application/port/out`: `100.0%` (`8/8`)
  - `order/adapter/out/persistence`: `100.0%` (`76/76`)
  - `order/adapter/in/web`: `96.7%` (`147/152`)
  - `portfolio/domain`: `99.5%` (`206/207`)
  - `portfolio/application/service`: `98.0%` (`50/51`)
  - `portfolio/adapter/out/persistence`: `93.0%` (`66/71`)
  - `portfolio/adapter/in/web`: `100.0%` (`79/79`)
  - `account/application/service`: `98.5%` (`328/333`)
  - `account/application/port/in`: `90.5%` (`57/63`)
  - `account/adapter/out/persistence`: `94.9%` (`75/79`)
  - Overall Total: `96.0%` (`4895/5097`)
- **Stage B Hardening Resolved**: Authoritative non-cached DB product lookup on trade execution (`getProductsByIds`), canonical currency hashing on `BUY` idempotency plus direct-port decimal scale guards, scalar unlocked balance fast-fail (`findBalanceByUserIdAndCurrency`) avoiding global system-account locks and Hibernate L1 cache pollution, outbox/control-char hygiene, and isolated integration test cleanup. Deferred non-blocking items for Phase 8: extra `V5` DB `CHECK` constraints, `portfolio_holdings` explicit currency column/projection, and proportional partial-sell rounding drift documentation.
- **Zero Modifications**: `auth/**` and `product/**` production code untouched; zero `RoundingMode`/`BigDecimal.setScale` outside `FinancialRounding`; zero `Double`/`Float`.
