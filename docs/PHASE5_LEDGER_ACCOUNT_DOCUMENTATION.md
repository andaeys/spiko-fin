# `spiko-fin` — Phase 5 Documentation: Immutable Double-Entry Ledger (`ledger`) & Cash Wallet (`account`)

> **Scope**: Acyclic hexagonal module architecture (`auth -> account -> ledger -> shared`), credit-normal double-entry accounting, canonical deadlock-free locking with Hibernate L1 cache safety, PostgreSQL-backed transactional idempotency & "1 Fail, All Fail" 5-table atomicity, Flyway `V3` immutability triggers, dual-invariant ledger reconciliation, and RBAC-protected REST endpoints.

---

## 1. Acyclic Hexagonal Module Graph & Cross-Phase Seams

Phase 5 preserves the strict **Hexagonal (Ports & Adapters)** boundaries enforced automatically on every build by `ArchitectureRulesTest`:

- **Domain Purity**: `ledger.domain` and `account.domain` are 100% pure Kotlin with zero `org.springframework`, `jakarta.persistence`, or `org.hibernate` imports.
- **Port Isolation**: Application services (`CashAccountService`, `LedgerPostingService`, `LedgerQueryService`, `ReconciliationService`) depend only on inbound/outbound port interfaces and domain models, never on concrete adapters.
- **Acyclic Module Dependencies**: Business modules may only depend on another business module's `application.port.in` or `domain` packages (`auth -> account -> ledger -> shared`). `ledger` has zero compile-time dependency on `account`, and `shared.domain` has zero dependency on any business module.
- **Phase 4 Seam Adoption**: `CashAccountService` implements `CashAccountProvisioningPort` (`@Transactional(propagation = Propagation.MANDATORY)`), replacing the Phase 4 persistence-only stub (`CashAccountProvisioningAdapter`) without modifying a single line in `auth`.
- **Phase 7 Seam (`CanonicalLockOrder` & `HoldingLockKey`)**: `com.spiko.fin.shared.domain.CanonicalLockOrder` already exposes `lockAccountsThenHoldings` (acquiring `AccountId` locks before `HoldingLockKey(userId, productId)` locks in unsigned 128-bit UUID order) ready for Phase 7 order execution.

```mermaid
flowchart LR
    Client["Web / Mobile / Postman"]

    subgraph AuthMod["auth Module"]
        AuthSvc["AuthService (register)"]
    end

    subgraph AccountMod["account Module (Hexagonal)"]
        AccCtrl["adapter/in/web: CashAccountController"]
        AccPortIn["application/port/in: CashAccountProvisioningPort, GetAccountBalanceUseCase, DepositUseCase, WithdrawUseCase"]
        AccSvc["application/service: CashAccountService"]
        AccDom["domain: CashAccount, AccountStatus"]
        AccPortOut["application/port/out: CashAccountRepositoryPort"]
        AccAdp["adapter/out/persistence: CashAccountPersistenceAdapter"]
    end

    subgraph LedgerMod["ledger Module (Hexagonal)"]
        LedCtrl["adapter/in/web: LedgerController"]
        LedPortIn["application/port/in: PostLedgerTransactionUseCase, QueryLedgerUseCase, ReconcileLedgerUseCase"]
        LedSvc["application/service: LedgerPostingService, LedgerQueryService, ReconciliationService"]
        LedDom["domain: LedgerTransaction, LedgerEntry, LedgerAccountType, ReconciliationReport"]
        LedPortOut["application/port/out: LedgerRepositoryPort"]
        LedAdp["adapter/out/persistence: LedgerPersistenceAdapter"]
    end

    subgraph SharedKernel["shared Kernel"]
        SharedSec["SecurityConfig + @CurrentUser"]
        SharedDom["shared/domain: Money, UuidV7, CanonicalLockOrder, HoldingLockKey"]
        SharedIdem["shared/idempotency: IdempotencyService + RequestHasher"]
        SharedOutbox["shared/outbox: OutboxEventPublisher"]
        SharedLock["shared/persistence: PostgresLockTimeout + PersistableUuidEntity"]
    end

    PG[("PostgreSQL 17 (V2, V3, V6)")]

    Client --> SharedSec
    SharedSec --> AccCtrl
    SharedSec --> LedCtrl

    AuthSvc -- "Phase 4 seam (port/in)" --> AccPortIn
    AccCtrl --> AccPortIn
    AccPortIn -. "implemented by" .-> AccSvc
    AccSvc --> AccDom
    AccSvc --> AccPortOut
    AccAdp -. "implements" .-> AccPortOut

    AccSvc -- "acyclic cross-module contract (port/in + domain)" --> LedPortIn
    LedCtrl --> LedPortIn
    LedPortIn -. "implemented by" .-> LedSvc
    LedSvc --> LedDom
    LedSvc --> LedPortOut
    LedAdp -. "implements" .-> LedPortOut

    AccSvc --> SharedDom
    AccSvc --> SharedIdem
    AccSvc --> SharedOutbox
    AccAdp --> SharedLock
    LedAdp --> SharedLock

    AccAdp --> PG
    LedAdp --> PG
    SharedIdem --> PG
    SharedOutbox --> PG
```

---

## 2. Double-Entry Credit-Normal Accounting Model & T-Account Flows

`spiko-fin` uses a **credit-normal** cash wallet ledger where every financial mutation creates an immutable `LedgerTransaction` containing at least two balanced `LedgerEntry` legs (`SUM(DEBIT) == SUM(CREDIT)` in the same ISO-4217 currency, `amount > 0`).

### 2.1 Account Classification (`LedgerAccountType`)

| Account Type | `isSystemAccount` | `allowsNegativeBalance` | Seeded / Provisioned Behavior |
| :--- | :---: | :---: | :--- |
| `USER_CASH` | `false` | `false` | Provisioned per investor on registration (`0.0000 USD`). Guarded by `CashAccount.debit` (`422 INSUFFICIENT_FUNDS`) and PostgreSQL `CHECK (account_type <> 'USER_CASH' OR balance >= 0)`. |
| `SYSTEM_CASH_CLEARING` | `true` | `true` | Seeded in `V2` (`00000000-0000-7000-8000-000000000001`). Clearing counterpart for external investor deposits and withdrawals. |
| `SYSTEM_INVESTMENT_POOL` | `true` | `true` | Seeded in `V2` (`00000000-0000-7000-8000-000000000002`). Counterpart reserved for Phase 7 buy/sell order settlement. |
| `SYSTEM_FEE_REVENUE` | `true` | `true` | Seeded in `V2` (`00000000-0000-7000-8000-000000000003`). Counterpart reserved for Phase 7 fee collection. |

### 2.2 Credit-Normal Posting Rules & T-Accounts

- **`CREDIT`** adds `amount` to `cash_accounts.balance` (`balance + amount`).
- **`DEBIT`** subtracts `amount` from `cash_accounts.balance` (`balance - amount`).
- Every `LedgerEntry` persists the exact post-mutation `balance_after` snapshot of its target account.

```mermaid
flowchart LR
    subgraph DepositFlow["Deposit Flow (reference_type = DEPOSIT)"]
        DepClr["SYSTEM_CASH_CLEARING: DEBIT amount (balance decreases)"]
        DepUsr["USER_CASH: CREDIT amount (balance increases)"]
        DepClr -- "balanced pair (DEBIT == CREDIT)" --> DepUsr
    end

    subgraph WithdrawFlow["Withdraw Flow (reference_type = WITHDRAW)"]
        WdrUsr["USER_CASH: DEBIT amount (balance decreases, >= 0)"]
        WdrClr["SYSTEM_CASH_CLEARING: CREDIT amount (balance increases)"]
        WdrUsr -- "balanced pair (DEBIT == CREDIT)" --> WdrClr
    end
```

| Operation | Leg 1 (`DEBIT`) | Leg 2 (`CREDIT`) | Investor Cash Impact | Clearing Account Impact |
| :--- | :--- | :--- | :--- | :--- |
| **Deposit** (`$100.0000`) | `SYSTEM_CASH_CLEARING` (`-100.0000`) | `USER_CASH` (`+100.0000`) | Balance rises by `$100.0000` | Contra balance decreases by `$100.0000` |
| **Withdraw** (`$40.0000`) | `USER_CASH` (`-40.0000`) | `SYSTEM_CASH_CLEARING` (`+40.0000`) | Balance drops by `$40.0000` | Contra balance rises by `$40.0000` |

### 2.3 Domain Invariants (`LedgerTransaction` & `CashAccount`)

- `LedgerTransaction.create(...)` validates:
  1. Non-blank description (`<= 500` characters).
  2. At least `MIN_ENTRIES = 2` entries, all bound to the same `LedgerTransactionId` and same currency.
  3. At least one `DEBIT` leg and at least one `CREDIT` leg.
  4. `totalDebits() == totalCredits()` (otherwise throws `LedgerImbalanceException`, HTTP `500 LEDGER_IMBALANCE`).
- `CashAccount.credit(...)` / `CashAccount.debit(...)` validate:
  1. `status == AccountStatus.ACTIVE` (otherwise throws `AccountFrozenException`, HTTP `422 ACCOUNT_FROZEN`).
  2. Currency match (`CurrencyMismatchException`, HTTP `422 CURRENCY_MISMATCH`) and strictly positive amount (`InvalidAmountException`, HTTP `422 INVALID_AMOUNT`).
  3. For non-system accounts (`USER_CASH`), `balance >= amount` on debit (otherwise throws `InsufficientFundsException`, HTTP `422 INSUFFICIENT_FUNDS`).

---

## 3. Concurrency, Deadlock Elimination & Hibernate L1 Cache Safety

Concurrent deposits/withdrawals on the same investor wallet — and across different investors who all touch the shared `SYSTEM_CASH_CLEARING` row — must never deadlock, read stale balances from JPA's first-level cache, or block HikariCP connection pools indefinitely.

### Five-Layer Concurrency Protocol

1. **Scalar ID Resolution (Hibernate L1 Cache Safety)**: `CashAccountService.executeClaimedMutation` resolves `userAccountId` (`findIdByUserIdAndCurrency`) and `clearingAccountId` (`findSystemAccountId`) as scalar `UUID` projections (`SELECT a.id FROM CashAccountJpaEntity ...`), **not** full `@Entity` objects. Keeping `CashAccountJpaEntity` out of Hibernate's `Session` persistence context before locking guarantees the subsequent `SELECT ... FOR UPDATE` loads fresh, locked database rows instead of returning stale L1-cached snapshots.
2. **Canonical Unsigned UUID Ordering (`CanonicalLockOrder`)**: `CanonicalLockOrder.orderAccountIds` deduplicates and sorts account UUIDs using `compareUuidsUnsigned` (unsigned 64-bit MSB, then unsigned 64-bit LSB), matching PostgreSQL's native `uuid` B-tree `ORDER BY id ASC`. Every transaction acquires row locks in identical ascending ID order, eliminating circular-wait deadlocks.
3. **Transaction-Scoped Lock Timeout (`PostgresLockTimeout`)**: Inside `CashAccountPersistenceAdapter.findAllByIdsForUpdate`, `PostgresLockTimeout.apply(entityManager)` executes `SET LOCAL lock_timeout = '5000ms'` before locking. Lock contention fails fast and maps via `GlobalExceptionHandler` to `409 LOCK_CONTENTION` (incrementing `spiko_lock_contention_total`).
4. **Pessimistic Row Write Lock (`PESSIMISTIC_WRITE`)**: `CashAccountJpaRepository.findAllByIdInOrderByIdAscForUpdate` executes `SELECT a FROM CashAccountJpaEntity a WHERE a.id IN :ids ORDER BY a.id ASC` with `@Lock(LockModeType.PESSIMISTIC_WRITE)` (`FOR UPDATE`).
5. **Optimistic `@Version` & Canonical Update Order**: `CashAccountJpaEntity` includes `@Version var version: Long = 0L` as defense-in-depth, and `CashAccountService.mutateAndPersistInCanonicalOrder` persists modified entities in the same `orderedIds` sequence (aligned with `hibernate.order_updates: true` and `PersistableUuidEntity` `isNew = false`).

```mermaid
sequenceDiagram
    participant T1 as Tx 1 (Deposit User A)
    participant T2 as Tx 2 (Withdraw User B)
    participant Svc as CashAccountService
    participant Lock as CanonicalLockOrder
    participant PG as PostgreSQL 17 (cash_accounts)

    par Concurrent Requests Sharing SYSTEM_CASH_CLEARING
        T1->>Svc: deposit(User A, $100)
        Svc->>PG: Scalar SELECT id (no L1 entity cached)
        Svc->>Lock: orderAccountIds([UserA_Acc, Clearing_Acc])
        Lock-->>Svc: [Clearing_Acc, UserA_Acc] (unsigned ASC)
        Svc->>PG: SET LOCAL lock_timeout = '5000ms'
        Svc->>PG: SELECT ... WHERE id IN (...) ORDER BY id ASC FOR UPDATE
        PG-->>T1: Locks Clearing_Acc then UserA_Acc
    and
        T2->>Svc: withdraw(User B, $50)
        Svc->>PG: Scalar SELECT id (no L1 entity cached)
        Svc->>Lock: orderAccountIds([UserB_Acc, Clearing_Acc])
        Lock-->>Svc: [Clearing_Acc, UserB_Acc] (unsigned ASC)
        Svc->>PG: SET LOCAL lock_timeout = '5000ms'
        Svc->>PG: SELECT ... WHERE id IN (...) ORDER BY id ASC FOR UPDATE
        Note over T2,PG: Waits cleanly behind T1 on Clearing_Acc (zero deadlock cycle)
    end

    T1->>PG: UPDATE cash_accounts (orderedIds, @Version check) + INSERT ledger + outbox + COMMIT
    PG-->>T2: Acquires Clearing_Acc then UserB_Acc
    alt Wait exceeded 5000ms
        PG-->>T2: LockTimeout / PessimisticLockingFailureException -> 409 LOCK_CONTENTION
    else Acquired within 5000ms
        T2->>PG: UPDATE cash_accounts + INSERT ledger + outbox + COMMIT
    end
```

---

## 4. Transactional Idempotency Replay & Strict Atomicity ("1 Fail, All Fail")

`CashAccountService.deposit` and `withdraw` execute inside a single Spring `@Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = [Throwable::class])` boundary wrapped around `IdempotencyService.execute(...)`. Every write spans **five PostgreSQL tables** atomically:

1. `idempotency_keys` — atomic claim (`IN_PROGRESS`) updated to `COMPLETED` with serialized `CachedCashOperationReceipt` JSONB (`response_status = 200`).
2. `cash_accounts` — updated `balance`, `version`, and `updated_at` for both `USER_CASH` and `SYSTEM_CASH_CLEARING`.
3. `ledger_transactions` — parent header row (`saveAndFlush` first so FK-dependent entry inserts succeed under `hibernate.order_inserts: true`).
4. `ledger_entries` — balanced `DEBIT` and `CREDIT` legs with post-mutation `balance_after` snapshots.
5. `outbox_events` — `PENDING` domain event (`DepositCompleted` or `WithdrawalCompleted` for aggregate `CASH_ACCOUNT`) via `OutboxEventPublisher.publish` (`Propagation.MANDATORY`).

If **any** step fails (validation, `InsufficientFundsException`, `AccountFrozenException`, `LedgerImbalanceException`, lock timeout, or DB constraint violation), PostgreSQL rolls back the entire transaction — leaving zero balance change, zero ledger entries, zero outbox events, and zero stale `IN_PROGRESS` or `COMPLETED` idempotency records.

```mermaid
flowchart TD
    Req["POST /api/v1/accounts/deposit or withdraw + Idempotency-Key"] --> Val["Validate key (<= 64 chars) and compute SHA-256 of CashIdempotencyPayload"]
    Val --> Claim["INSERT INTO idempotency_keys (..., status='IN_PROGRESS') ON CONFLICT (user_id, idempotency_key) DO NOTHING"]

    Claim -- "rowsClaimed == 1 (Fresh Claim)" --> Scalar["Resolve scalar AccountIds (USER_CASH + SYSTEM_CASH_CLEARING)"]
    Scalar --> Lock["CanonicalLockOrder + SET LOCAL lock_timeout = '5000ms' + FOR UPDATE"]
    Lock --> Mutate["CashAccount.credit/debit + save in canonical order (@Version)"]
    Mutate --> Ledger["LedgerPostingService.post (Propagation.MANDATORY, saveAndFlush tx + entries)"]
    Ledger --> Outbox["OutboxEventPublisher.publish (Propagation.MANDATORY, PENDING event)"]
    Outbox --> Complete["Mark idempotency_keys COMPLETED with JSONB CachedCashOperationReceipt"]
    Complete --> Commit["Single ACID COMMIT across all 5 tables -> 200 OK"]

    Mutate -. "Any Throwable (422 / 409 / 500)" .-> Rollback["Full PostgreSQL ROLLBACK: 0 writes across all 5 tables"]

    Claim -- "rowsClaimed == 0 (Key Already Exists)" --> Load["Load existing idempotency_keys row"]
    Load --> HashCheck{"request_hash == incoming SHA-256?"}
    HashCheck -- "Mismatch" --> Err422["422 IDEMPOTENCY_KEY_CONFLICT"]
    HashCheck -- "Match & IN_PROGRESS / FAILED" --> Err409["409 CONCURRENT_MODIFICATION"]
    HashCheck -- "Match & COMPLETED" --> Replay["Deserialize CachedCashOperationReceipt + increment spiko_idempotency_replays_total -> 200 OK + Idempotency-Replayed: true"]
```

```mermaid
sequenceDiagram
    participant C as Client
    participant Ctrl as CashAccountController
    participant Svc as CashAccountService (@Transactional)
    participant Idem as IdempotencyService
    participant PG as PostgreSQL 17

    Note over C,PG: Attempt 1 — Fresh Execution
    C->>Ctrl: POST /api/v1/accounts/deposit (Idempotency-Key: K1, $250.00 USD)
    Ctrl->>Svc: deposit(DepositCommand)
    Svc->>Idem: execute(IdempotencyRequest)
    Idem->>PG: INSERT INTO idempotency_keys ... ON CONFLICT DO NOTHING -> 1 row
    Svc->>PG: Lock & update cash_accounts, INSERT ledger_transactions/entries, INSERT outbox_events
    Idem->>PG: UPDATE idempotency_keys SET status='COMPLETED', response_body=...
    PG-->>Svc: COMMIT (all 5 tables)
    Svc-->>Ctrl: CashTransactionResult (replayed=false)
    Ctrl-->>C: 200 OK (replayed=false, no Idempotency-Replayed header)

    Note over C,PG: Attempt 2 — Network Retry with Same Key & Payload
    C->>Ctrl: POST /api/v1/accounts/deposit (Idempotency-Key: K1, $250.00 USD)
    Ctrl->>Svc: deposit(DepositCommand)
    Svc->>Idem: execute(IdempotencyRequest)
    Idem->>PG: INSERT INTO idempotency_keys ... ON CONFLICT DO NOTHING -> 0 rows
    Idem->>PG: SELECT * FROM idempotency_keys WHERE user_id=? AND idempotency_key='K1'
    Idem-->>Svc: IdempotentResult (CachedCashOperationReceipt, replayed=true)
    Ctrl-->>C: 200 OK (Idempotency-Replayed: true, body.replayed=true, 0 DB mutations)
```

---

## 5. Dual-Invariant Reconciliation & Immutability Triggers (`V3`)

### 5.1 Database-Level Append-Only Immutability (`V3__create_ledger_immutability_triggers.sql`)

Both `ledger_transactions` and `ledger_entries` are protected at two layers:
1. **JPA Mapping**: Every column on `LedgerTransactionJpaEntity` and `LedgerEntryJpaEntity` is declared `updatable = false`.
2. **PostgreSQL `BEFORE UPDATE OR DELETE` Triggers**: `trg_prevent_ledger_transactions_mutation` and `trg_prevent_ledger_entries_mutation` invoke `prevent_ledger_mutation()`, raising SQLSTATE `restrict_violation` (`23001`) if any `UPDATE` or `DELETE` is attempted — even directly via SQL. Corrections must always be posted as new offsetting ledger transactions.

### 5.2 Dual-Invariant Reconciliation (`GET /api/v1/admin/ledger/reconcile`)

`ReconciliationService.reconcile()` executes inside `@Transactional(readOnly = true)` (`@Observed(name = "spiko.ledger.reconcile")`) and verifies two independent accounting invariants across the entire ledger via `LedgerPersistenceAdapter`:

| Invariant | Native SQL Verification | Failure Condition (`HAVING`) | Output Field |
| :--- | :--- | :--- | :--- |
| **1. Per-Transaction Double-Entry Balance** | `SQL_FIND_UNBALANCED_TRANSACTIONS`: aggregates `ledger_transactions LEFT JOIN ledger_entries` grouped by `(lt.id, le.currency)` | `COUNT(le.id) < 2` OR `SUM(DEBIT) <> SUM(CREDIT)` | `transactionImbalances` (`TransactionImbalance`) |
| **2. Account Cached Balance vs. Entry Sum** | `SQL_FIND_ACCOUNT_BALANCE_DISCREPANCIES`: aggregates `cash_accounts LEFT JOIN ledger_entries` | `ca.balance <> COALESCE(SUM(CREDIT - DEBIT), 0)` | `accountDiscrepancies` (`AccountBalanceDiscrepancy`) |

When `report.balanced == false`, `ReconciliationService` increments `spiko_reconciliation_failures_total` (`FintechMetrics.recordReconciliationFailure()`), logs an error, and records an audit event (`LEDGER_RECONCILIATION_DRIFT`, outcome `DRIFT_DETECTED`).

---

## 6. Database Schema (Phase 5 Tables)

```mermaid
erDiagram
    users ||--o{ cash_accounts : "owns USER_CASH"
    users ||--o{ idempotency_keys : "scopes keys"
    cash_accounts ||--o{ ledger_entries : "records legs"
    ledger_transactions ||--o{ ledger_entries : "contains balanced legs"

    cash_accounts {
        uuid id PK "UUIDv7 or deterministic system UUID"
        uuid user_id FK "NULL for SYSTEM_* accounts"
        varchar account_type "USER_CASH | SYSTEM_*"
        varchar currency "3-char ISO-4217 (default USD)"
        numeric balance "NUMERIC(19,4), >= 0 for USER_CASH"
        varchar status "ACTIVE | FROZEN"
        bigint version "Optimistic lock (@Version)"
        timestamptz updated_at
    }

    ledger_transactions {
        uuid id PK "UUIDv7 (append-only, V3 trigger)"
        varchar reference_type "DEPOSIT | WITHDRAW | BUY | SELL"
        uuid reference_id "Business correlation UUID"
        varchar description "1..500 chars"
        timestamptz created_at
    }

    ledger_entries {
        uuid id PK "UUIDv7 (append-only, V3 trigger)"
        uuid transaction_id FK "References ledger_transactions"
        uuid account_id FK "References cash_accounts"
        varchar entry_type "DEBIT | CREDIT"
        numeric amount "NUMERIC(19,4), > 0"
        varchar currency "3-char ISO-4217"
        numeric balance_after "NUMERIC(19,4) snapshot"
        timestamptz created_at
    }

    idempotency_keys {
        uuid id PK "UUIDv7"
        uuid user_id FK "Scoped per investor"
        varchar idempotency_key "Max 64 chars"
        varchar request_hash "64-char SHA-256 hex digest"
        varchar status "IN_PROGRESS | COMPLETED | FAILED"
        integer response_status "HTTP status (200)"
        jsonb response_body "CachedCashOperationReceipt"
        timestamptz created_at
        timestamptz expires_at
    }

    outbox_events {
        uuid id PK "UUIDv7"
        varchar aggregate_type "CASH_ACCOUNT"
        uuid aggregate_id "cash_accounts.id"
        varchar event_type "DepositCompleted | WithdrawalCompleted"
        jsonb payload "Event payload JSON"
        varchar status "PENDING | PUBLISHED"
        timestamptz created_at
    }
```

---

## 7. REST API Surface, Security/RBAC & Telemetry

### 7.1 Endpoints & RBAC Matrix

All routes require a valid RS256 Bearer JWT verified by `SecurityConfig` and enforce defense-in-depth `@PreAuthorize` annotations. Investor endpoints derive identity strictly from `@CurrentUser currentUser: AuthenticatedUser` (`jwt.sub`) for BOLA protection.

| Method & Path | Allowed Roles | Required Headers / Params | Success Status | Key Error Codes |
| :--- | :---: | :--- | :---: | :--- |
| `GET /api/v1/accounts/me` | `INVESTOR` | `currency` (optional, default `USD`) | `200 OK` | `400 INVALID_PARAMETER`, `401 UNAUTHORIZED`, `403 FORBIDDEN`, `404 RESOURCE_NOT_FOUND` |
| `POST /api/v1/accounts/deposit` | `INVESTOR` | `Idempotency-Key` (1..64 chars), `CashMutationRequest` (`amount >= 0.0001`, `currency`, optional `description`) | `200 OK` (`Idempotency-Replayed: true` on replay) | `400 VALIDATION_FAILED` / `MISSING_REQUIRED_HEADER`, `409 LOCK_CONTENTION` / `CONCURRENT_MODIFICATION`, `422 ACCOUNT_FROZEN` / `IDEMPOTENCY_KEY_CONFLICT` |
| `POST /api/v1/accounts/withdraw` | `INVESTOR` | `Idempotency-Key` (1..64 chars), `CashMutationRequest` | `200 OK` (`Idempotency-Replayed: true` on replay) | Same as deposit + `422 INSUFFICIENT_FUNDS` |
| `GET /api/v1/ledger/me` | `INVESTOR` | `currency` (`USD`), `page` (`0`), `size` (`20`, max `100`) | `200 OK` (`PageResponse<LedgerEntryResponse>`) | `400 VALIDATION_FAILED` / `INVALID_PARAMETER`, `401 UNAUTHORIZED`, `403 FORBIDDEN` |
| `GET /api/v1/admin/ledger/reconcile` | `ADMIN`, `AUDITOR` | None | `200 OK` (`ReconciliationResponse`) | `401 UNAUTHORIZED`, `403 FORBIDDEN` |

### 7.2 Sample `200 OK` Response (`POST /api/v1/accounts/deposit`)

```json
{
  "success": true,
  "data": {
    "transactionId": "01a25a10-2c44-7b8e-9a11-4f8b92c01122",
    "accountId": "01a259fc-b765-762a-bd82-87fe9a34d979",
    "operationType": "DEPOSIT",
    "amount": "250.0000",
    "currency": "USD",
    "balanceAfter": "250.0000",
    "createdAt": "2026-12-10T10:15:30.123Z",
    "replayed": false
  },
  "error": null,
  "meta": {
    "timestamp": "2026-12-10T10:15:30.150Z",
    "requestId": "req-01a25a10-...",
    "traceId": "7d19f23577b34da6a3ce929d0e0e9911",
    "pagination": null
  }
}
```

### 7.3 Observability & Audit Instrumentation

| Signal | Name / Identifiers | Emitted By |
| :--- | :--- | :--- |
| **Micrometer Observations (`@Observed`)** | `spiko.account.{provision,balance,deposit,withdraw}`, `spiko.ledger.{post,query,reconcile}` | `CashAccountService`, `LedgerPostingService`, `LedgerQueryService`, `ReconciliationService` |
| **Prometheus Counters (`FintechMetrics`)** | `spiko_deposits_total`, `spiko_withdrawals_total`, `spiko_idempotency_replays_total`, `spiko_lock_contention_total`, `spiko_reconciliation_failures_total` | `CashAccountService`, `IdempotencyService`, `GlobalExceptionHandler`, `ReconciliationService` |
| **Structured Audit Events (`AuditLogger`)** | `CASH_DEPOSIT` (`success`/`failure`), `CASH_WITHDRAWAL` (`success`/`failure`), `LEDGER_RECONCILIATION_DRIFT` (`DRIFT_DETECTED`) | `CashAccountService`, `ReconciliationService` |
