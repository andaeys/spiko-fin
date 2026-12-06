# Hexagonal Architecture Explained Simply (The `spiko-fin` Guide)

> **Who is this guide for?**  
> Anyone working on `spiko-fin` who wants to understand **Hexagonal Architecture** (also called **Ports & Adapters**) from scratch — in super simple, everyday language — with concrete examples from this project.

---

## 1. The "Baby Language" Explanation (TL;DR)

Imagine you have a **Nintendo Switch (a game console)**.

- **The Console's Brain** runs the game (Mario jumping, collecting coins, checking if you have enough coins to buy a power-up).
- **The Slots on the Console** are the **USB-C port** and **HDMI port**. Notice that the console *decides the shape of the slot*.
- **The Plugs & Cables** are the things you plug into those slots:
  - On the **left side (Input)**: a Pro Controller, Joy-Cons, or a Keyboard — *things that tell the console what to do*.
  - On the **right side (Output)**: a Sony TV, a Dell Monitor, or a MicroSD card — *things the console uses to show or save stuff*.

**Here is the magic:**  
If you unplug your Sony TV and plug in a Samsung TV, **does Mario forget how to jump?**  
**NO!** The game inside the console doesn't even know or care what brand of TV is plugged in. As long as the cable fits the HDMI slot, everything works.

**That is literally all Hexagonal Architecture is!**

| Game Console Analogy | Hexagonal Architecture Name | In `spiko-fin` |
| :--- | :--- | :--- |
| The Game Brain (Mario's rules) | **Domain** (`domain/`) | Pure Kotlin business rules (`Money`, `CashAccount`, `PricingCalculator`, `LedgerTransaction`) |
| The Game Manager (coordinates steps) | **Application Service** (`application/service/`) | Use-case coordinators (`CashAccountService`, `OrderExecutionService`, `AuthService`) |
| The Controller Slot ("Press A to Jump") | **Input Port** (`application/port/in/`) | Use-case interfaces (`DepositUseCase`, `BuyProductUseCase`) |
| The TV / SD Card Slot ("Save my game") | **Output Port** (`application/port/out/`) | Repository & cache interfaces (`CashAccountRepositoryPort`, `ProductCachePort`) |
| The Controller you hold | **Input Adapter** (`adapter/in/`) | REST API Controllers (`CashAccountController`, `OrderController`) |
| The SD Card / TV plugged in | **Output Adapter** (`adapter/out/`) | PostgreSQL JPA repositories (`CashAccountJpaEntity`), Redis (`RedisTokenDenylistAdapter`) |

---

## 2. Wait — Why Is It Called "Hexagonal"? Are There 6 Layers?

**No!** This confuses almost everyone at first.

There are **NOT** 6 layers. The inventor (Alistair Cockburn) just drew a **6-sided shape (a hexagon)** on a whiteboard so he had enough flat edges to draw different plugs sticking into the center:
- Side 1: Web REST API
- Side 2: Automated Tests
- Side 3: PostgreSQL Database
- Side 4: Redis Cache
- Side 5: Admin CLI / Scheduled Job
- Side 6: Message Queue / Outbox

The shape is just a visual trick to show: **"The business brain sits safely in the middle, and the messy outside world plugs into its edges."**

---

## 3. The 3 Rings of `spiko-fin` (From Inside Out)

Every business module in `spiko-fin` (`auth`, `ledger`, `account`, `product`, `portfolio`, `order`) follows the exact same 3-ring structure:

```mermaid
flowchart LR
    subgraph OutsideLeft["OUTSIDE WORLD (Driving / Input)"]
        Client["Web / Mobile App"]
        WebAdapter["adapter/in/web<br/>(REST Controllers + DTOs)"]
    end

    subgraph Hexagon["THE HEXAGON (Your Core Business Brain)"]
        PortIn["application/port/in<br/>(Use Case Interfaces)"]
        AppSvc["application/service<br/>(Use Case Coordinators)"]
        Domain["domain<br/>(Pure Kotlin Rules & Math)"]
        PortOut["application/port/out<br/>(Storage & External Interfaces)"]
    end

    subgraph OutsideRight["OUTSIDE WORLD (Driven / Output)"]
        JpaAdapter["adapter/out/persistence<br/>(JPA Entities + PostgreSQL)"]
        RedisAdapter["adapter/out/redis<br/>(Redis Cache / Denylist)"]
    end

    Client -- "HTTP JSON" --> WebAdapter
    WebAdapter -- "calls" --> PortIn
    PortIn -. "implemented by" .-> AppSvc
    AppSvc -- "uses" --> Domain
    AppSvc -- "calls" --> PortOut
    JpaAdapter -. "implements" .-> PortOut
    RedisAdapter -. "implements" .-> PortOut
```

Let's look at each ring in plain English.

### Ring 1: `domain/` — The Pure Business Brain (Center)
- **What lives here:** The rules of finance and investing.
  - *"You cannot withdraw more money than your balance."*
  - *"You cannot add USD to EUR."*
  - *"Every ledger transaction must have `SUM(DEBIT) == SUM(CREDIT)`."*
  - *"Every money amount is rounded using Banker's Rounding to 4 decimal places."*
- **Real examples already in `spiko-fin`:**
  - `shared/domain/Money.kt` — immutable money value object with currency checks.
  - `shared/domain/Quantity.kt` — fractional investment units (8 decimal places).
  - `shared/domain/FinancialRounding.kt` — single centralized rounding policy.
  - `shared/domain/ClockProvider.kt` — a port for getting the current time.
- **Upcoming examples from `ARCHITECTURE_PLAN.md`:**
  - `account/domain/CashAccount.kt`
  - `ledger/domain/LedgerTransaction.kt`
  - `order/domain/PricingCalculator.kt`
  - `portfolio/domain/PortfolioHolding.kt`
- **Strict rule:** **ZERO** Spring (`@Service`, `@Component`), **ZERO** JPA (`@Entity`, `@Table`), **ZERO** Jackson JSON annotations, **ZERO** SQL, **ZERO** Redis! Just pure Kotlin.

---

### Ring 2: `application/` — The Manager & The Sockets
This ring wraps around `domain/` and has 3 sub-folders:

1. **`application/port/in/` (Input Ports = The Buttons on the Machine)**
   - Simple Kotlin `interface`s that describe *what a user can ask this module to do*.
   - Example: `DepositUseCase`, `WithdrawUseCase`, `BuyProductUseCase`, `GetPortfolioUseCase`.
   - Think of this as the **restaurant menu**: it lists what you can order, not how it's cooked.

2. **`application/service/` (Application Services = The Chef / Coordinator)**
   - Classes that **implement** the Input Ports (e.g., `CashAccountService implements DepositUseCase, WithdrawUseCase`).
   - They coordinate the workflow step-by-step:
     1. Check idempotency (is this a duplicate click?).
     2. Ask an Output Port to fetch & lock the data from storage.
     3. Tell the `domain/` object to run the business rule (e.g., `account.credit(amount)`).
     4. Ask an Output Port to save the updated data.
     5. Ask the `ledger` module to record the double-entry journal.
   - Usually holds `@Transactional` so all steps succeed or fail together ("1 fail, all fail").

3. **`application/port/out/` (Output Ports = The Storage & Tool Sockets)**
   - Simple Kotlin `interface`s describing *what the application needs from the outside world* — without saying *how* it's done.
   - Example: `CashAccountRepositoryPort` says: *"Give me a way to `findByIdForUpdate(accountId)` and `save(account)`."*
   - Notice it does **NOT** mention PostgreSQL, Hibernate, SQL, or JPA!

---

### Ring 3: `adapter/` — The Outside World Plugs
This is where all the "dirty" framework and technology code lives:

1. **`adapter/in/` (Driving / Primary Adapters — Who talks to us?)**
   - In `spiko-fin`, this is `adapter/in/web/` (Spring `@RestController`s + Request/Response DTOs).
   - Its **only** job is translation:
     - Take an HTTP JSON request (`DepositRequest`).
     - Validate basic syntax (`@NotNull`, `@NotBlank`).
     - Call the Input Port (`depositUseCase.deposit(...)`).
     - Wrap the result in our standard `ApiResponse<T>` JSON envelope.
   - **Zero business logic** lives in controllers!

2. **`adapter/out/` (Driven / Secondary Adapters — Who do we talk to?)**
   - In `spiko-fin`, this is:
     - `adapter/out/persistence/` — JPA `@Entity` classes (`CashAccountJpaEntity`), Spring Data `JpaRepository`s, and an adapter class that translates `CashAccount` (domain) <-> `CashAccountJpaEntity` (database row).
     - `adapter/out/redis/` — Redis implementations like `RedisTokenDenylistAdapter` or `RedisProductCacheAdapter`.
   - They **implement** the `application/port/out/` interfaces.

---

## 4. The Golden Rule: Arrows ONLY Point Inward!

If you remember **only one rule** from this entire document, remember this:

> **The outside knows about the inside. The inside NEVER knows about the outside.**

```text
adapter  --->  application  --->  domain
(knows about)   (knows about)     (knows about NOTHING outside!)
```

### Wait: How does `application/service` save to PostgreSQL if it can't import `adapter/out/persistence`?!

This is the classic "aha!" moment of **Dependency Inversion (the 'D' in SOLID)**:

- **Traditional (bad) way:**  
  `CashAccountService` directly imports `CashAccountJpaRepository` (PostgreSQL/Hibernate). Now your business logic is glued to JPA forever.
- **Hexagonal way:**
  1. `application/port/out/` defines an interface: `CashAccountRepositoryPort`.
  2. `CashAccountService` calls `CashAccountRepositoryPort` (its own interface!).
  3. `adapter/out/persistence/CashAccountPersistenceAdapter` **implements** `CashAccountRepositoryPort` and talks to PostgreSQL.
  4. At startup, Spring wires them together automatically (Dependency Injection).

So at **compile time**, the dependency arrow points **INWARD** (`adapter` -> `port/out`).  
At **runtime**, `CashAccountService` calls the interface, and PostgreSQL does the work!

### Automated "Architecture Police" in `spiko-fin`!

You don't even have to rely on memory to follow this rule. `spiko-fin` already has **ArchUnit** tests in `src/test/kotlin/com/spiko/fin/ArchitectureRulesTest.kt` that run on every `./gradlew check`:

```kotlin
// From src/test/kotlin/com/spiko/fin/ArchitectureRulesTest.kt
@ArchTest
val domainMustNotDependOnFrameworkOrAdapters: ArchRule =
    noClasses()
        .that().resideInAPackage("..domain..")
        .should().dependOnClassesThat()
        .resideInAnyPackage(
            "org.springframework..",
            "jakarta.persistence..",
            "org.hibernate..",
            "..adapter..",
        )

@ArchTest
val applicationMustNotDependOnAdapters: ArchRule =
    noClasses()
        .that().resideInAPackage("..application..")
        .should().dependOnClassesThat()
        .resideInAPackage("..adapter..")
```

If someone accidentally puts `@Entity` on a `domain/` class or imports a `JpaRepository` inside `application/service/`, **the build immediately fails!**

---

## 5. Step-by-Step Real Example: "Investor Deposits \$1,000"

Let's trace what happens in `spiko-fin` when an investor clicks **"Deposit \$1,000"** in the mobile app (`POST /api/v1/accounts/deposit`).

```mermaid
sequenceDiagram
    participant App as Mobile App
    participant Ctrl as CashAccountController<br/>(adapter/in/web)
    participant PortIn as DepositUseCase<br/>(application/port/in)
    participant Svc as CashAccountService<br/>(application/service)
    participant Dom as CashAccount<br/>(domain)
    participant PortOut as CashAccountRepositoryPort<br/>(application/port/out)
    participant Jpa as CashAccountPersistenceAdapter<br/>(adapter/out/persistence)
    participant DB as PostgreSQL

    App->>Ctrl: POST /api/v1/accounts/deposit {"amount": "1000.00"}
    Ctrl->>PortIn: deposit(DepositCommand(userId, Money.of("1000.00")))
    PortIn->>Svc: (Spring routes to implementation)
    Svc->>PortOut: findByUserIdForUpdate(userId)
    PortOut->>Jpa: (Spring routes to JPA adapter)
    Jpa->>DB: SELECT * FROM cash_accounts WHERE user_id = ? FOR UPDATE
    DB-->>Jpa: Row data (balance = 200.00)
    Jpa-->>Svc: Pure domain CashAccount(balance = 200.00 USD)
    Svc->>Dom: account.credit(Money.of("1000.00"))
    Note over Dom: Pure Kotlin check:<br/>1. Is account ACTIVE?<br/>2. Is amount > 0?<br/>3. Same currency?<br/>Returns new balance = 1200.00 USD
    Dom-->>Svc: Updated CashAccount(balance = 1200.00 USD)
    Svc->>PortOut: save(updatedAccount)
    PortOut->>Jpa: Maps domain -> JPA entity & saves
    Jpa->>DB: UPDATE cash_accounts SET balance = 1200.00
    Svc-->>Ctrl: DepositResult(newBalance = 1200.00 USD)
    Ctrl-->>App: 200 OK ApiResponse JSON
```

Here is how each file looks in simplified Kotlin so you can see how clean each piece is:

### Step 1: The Input Adapter (`account/adapter/in/web/CashAccountController.kt`)
*Role: Speaks HTTP & JSON. Knows nothing about SQL or ledger math.*
```kotlin
@RestController
@RequestMapping("/api/v1/accounts")
class CashAccountController(
    private val depositUseCase: DepositUseCase, // Depends on INPUT PORT, not the concrete service!
) {
    @PostMapping("/deposit")
    fun deposit(
        @AuthenticationPrincipal jwt: Jwt,
        @RequestHeader("Idempotency-Key") idempotencyKey: String,
        @Valid @RequestBody request: DepositRequest,
    ): ApiResponse<DepositResponse> {
        val command = DepositCommand(
            userId = UserId(UUID.fromString(jwt.subject)),
            amount = Money.of(request.amount, request.currency),
            idempotencyKey = idempotencyKey,
        )
        val result = depositUseCase.deposit(command)
        return ApiResponse.ok(DepositResponse.from(result))
    }
}
```

### Step 2: The Input Port (`account/application/port/in/DepositUseCase.kt`)
*Role: The "button" interface.*
```kotlin
interface DepositUseCase {
    fun deposit(command: DepositCommand): DepositResult
}
```

### Step 3: The Pure Domain Model (`account/domain/CashAccount.kt`)
*Role: Pure business rules. Uses `Money` from `shared/domain/Money.kt`. Zero Spring, zero JPA!*
```kotlin
data class CashAccount(
    val id: AccountId,
    val userId: UserId?,
    val balance: Money,
    val status: AccountStatus,
    val version: Long,
) {
    fun credit(amount: Money): CashAccount {
        requireActive()
        amount.requirePositive()
        balance.requireSameCurrency(amount)
        return copy(balance = balance + amount)
    }

    fun debit(amount: Money): CashAccount {
        requireActive()
        amount.requirePositive()
        balance.requireSameCurrency(amount)
        if (balance < amount) {
            throw InsufficientFundsException(requested = amount, available = balance)
        }
        return copy(balance = balance - amount)
    }

    private fun requireActive() {
        if (status != AccountStatus.ACTIVE) {
            throw AccountFrozenException(id)
        }
    }
}
```
Look how readable that is! A business analyst or junior dev can read `CashAccount` in 10 seconds and understand the exact money rules without seeing a single SQL query or HTTP header.

### Step 4: The Output Port (`account/application/port/out/CashAccountRepositoryPort.kt`)
*Role: The "storage socket".*
```kotlin
interface CashAccountRepositoryPort {
    fun findByUserIdForUpdate(userId: UserId): CashAccount?
    fun save(account: CashAccount): CashAccount
}
```

### Step 5: The Application Service (`account/application/service/CashAccountService.kt`)
*Role: The coordinator inside a single `@Transactional` boundary.*
```kotlin
@Service
class CashAccountService(
    private val cashAccountRepo: CashAccountRepositoryPort, // Output port!
    private val postLedgerUseCase: PostLedgerTransactionUseCase, // Another module's input port!
) : DepositUseCase {

    @Transactional(rollbackFor = [Throwable::class])
    override fun deposit(command: DepositCommand): DepositResult {
        // 1. Fetch & lock account via output port
        val account = cashAccountRepo.findByUserIdForUpdate(command.userId)
            ?: throw AccountNotFoundException(command.userId)

        // 2. Execute pure domain logic
        val updated = account.credit(command.amount)

        // 3. Persist updated account via output port
        cashAccountRepo.save(updated)

        // 4. Record balanced double-entry journal via ledger module's input port
        postLedgerUseCase.post(/* DEBIT SYSTEM_CASH_CLEARING, CREDIT USER_CASH */)

        return DepositResult(accountId = updated.id, newBalance = updated.balance)
    }
}
```

### Step 6: The Output Adapter (`account/adapter/out/persistence/CashAccountPersistenceAdapter.kt`)
*Role: Translates between pure `CashAccount` and PostgreSQL `CashAccountJpaEntity`.*
```kotlin
@Component
class CashAccountPersistenceAdapter(
    private val jpaRepository: SpringDataCashAccountRepository,
) : CashAccountRepositoryPort {

    override fun findByUserIdForUpdate(userId: UserId): CashAccount? =
        jpaRepository.findByUserIdForUpdate(userId.value)?.toDomain()

    override fun save(account: CashAccount): CashAccount =
        jpaRepository.save(CashAccountJpaEntity.fromDomain(account)).toDomain()
}
```

---

## 6. How Multiple Modules Talk to Each Other (Modular Monolith)

In `spiko-fin`, we don't have just one giant hexagon — we have **6 small hexagons** living in one deployable app (a **Modular Monolith**):

1. `auth` — Login, JWT, Refresh Tokens
2. `ledger` — Immutable Double-Entry Accounting
3. `account` — Cash Wallet (Deposit / Withdraw)
4. `product` — Investment Catalog & NAV Prices
5. `portfolio` — Holdings & P&L Valuation
6. `order` — Buy & Sell Execution

Plus `shared/` (common value objects like `Money`, `Quantity`, `ErrorCode`, `ApiResponse`).

### The Rule for Talking Across Modules

When an investor clicks **"Buy \$500 of Mutual Fund"**, the `order` module needs help from `product`, `account`, `portfolio`, and `ledger`.

- **FORBIDDEN:** `order` directly querying `portfolio_holdings` JPA table or calling `LedgerRepositoryPort`.
- **ALLOWED:** `order` talks **ONLY** to the other modules' **`application/port/in/`** interfaces!

```mermaid
flowchart TB
    OrderSvc["order/application/service/<br/>OrderExecutionService"]

    ProdPort["product/application/port/in/<br/>GetProductUseCase"]
    AcctPort["account/application/port/in/<br/>DebitAccountPort"]
    PortfPort["portfolio/application/port/in/<br/>UpdateHoldingPort"]
    LedgPort["ledger/application/port/in/<br/>PostLedgerTransactionUseCase"]

    OrderSvc --> ProdPort
    OrderSvc --> AcctPort
    OrderSvc --> PortfPort
    OrderSvc --> LedgPort
```

**Think of it like neighbors:**  
You knock on your neighbor's **front door (`port/in`)**. You NEVER climb through their back window and open their fridge (`adapter/out/persistence`)!

---

## 7. Why Go Through This Effort? (The 4 Superpowers)

At first glance, having `CashAccount` (domain) AND `CashAccountJpaEntity` (adapter) feels like "extra classes." Why is it 100% worth it in a fintech backend?

### Superpower 1: Super-Fast, Painless Unit Tests
Because `domain/` and `application/service/` have zero Spring or PostgreSQL dependencies:
- You can test `CashAccount.debit()`, `PricingCalculator`, or `OrderExecutionService` in **5 milliseconds** on pure JVM!
- Need to test a time-sensitive feature (like expired refresh tokens)? Plug in a fake `ClockProvider` instead of waiting real seconds!
- Need to test `CashAccountService`? Pass a MockK mock for `CashAccountRepositoryPort` — no Docker container needed for unit tests.

### Superpower 2: Swap Technology Without Touching Money Math
- Want to swap Redis for Valkey or Memcached? Only touch `adapter/out/redis/`.
- Want to add a gRPC API or Kafka consumer alongside REST? Just add `adapter/in/grpc/` or `adapter/in/kafka/` calling the **exact same `DepositUseCase`**.
- Want to replace Hibernate/JPA with raw JDBC or jOOQ for ultra-high speed? Only touch `adapter/out/persistence/`. Your core financial rules stay 100% untouched.

### Superpower 3: No "Leaky Framework" Bugs in Financial Logic
In non-hexagonal apps, people put `@Entity` directly on domain objects. Then:
- Hibernate mutates fields behind your back (dirty checking), bypassing your validation rules.
- Lazy-loading crashes (`LazyInitializationException`) explode in random places.
- Jackson accidentally serializes `passwordHash` or internal DB fields into JSON responses.

Hexagonal Architecture completely eliminates this class of bugs because domain objects, JPA entities, and HTTP DTOs are cleanly separated.

### Superpower 4: Easy Microservices Later (If You Ever Need Them)
Because `ledger` or `order` already hides its database behind `port/in` interfaces, if `spiko-fin` grows to 10 million users and you want to move `ledger` to its own server, you barely touch `order` — you just swap the local port call for an HTTP/gRPC client adapter!

---

## 8. Common Mistakes (Do's & Don'ts Cheat Sheet)

| Don't Do This ❌ | Do This Instead ✅ | Why? |
| :--- | :--- | :--- |
| Put `@Entity` or `@Table` on `CashAccount` in `domain/` | Keep `CashAccount` pure Kotlin; put `@Entity` on `CashAccountJpaEntity` in `adapter/out/persistence/` | Keeps domain clean and avoids Hibernate dirty-checking traps |
| Inject `SpringDataCashAccountRepository` into `CashAccountService` | Inject `CashAccountRepositoryPort` (interface in `application/port/out/`) | Preserves Dependency Inversion (enforced by ArchUnit) |
| Put fee math or balance checks in `OrderController` | Put math in `domain/PricingCalculator.kt` and checks in `domain/` or `application/service/` | Controllers should only translate HTTP <-> Use Cases |
| Return a `domain` object or `JpaEntity` directly from a Controller | Map to a dedicated `Response` DTO wrapped in `ApiResponse<T>` | Prevents accidental data leaks and keeps API contracts stable |
| Have `order` module import `portfolio`'s `JpaEntity` | Have `order` call `portfolio`'s `application/port/in/` interface | Keeps modules decoupled so one module's DB refactor doesn't break others |
| Call `Instant.now()` or `BigDecimal.setScale(...)` directly | Inject `ClockProvider` and call `FinancialRounding` | Keeps time deterministic in tests and prevents rounding drift |

---

## 9. Quick Folder-to-Role Reference for `spiko-fin`

Whenever you create a new file in `spiko-fin`, use this table to know **exactly** where it belongs:

| Package Path | Baby-Language Role | Can Import | Must NEVER Import |
| :--- | :--- | :--- | :--- |
| `shared/domain/` | Common money/math building blocks (`Money`, `Quantity`, `ErrorCode`) | Pure Kotlin + Java stdlib | Spring, JPA, Jackson, any business module |
| `<module>/domain/` | Pure business rules & entities for this module | Pure Kotlin + `shared/domain` | Spring, JPA, Hibernate, `adapter/`, `application/` |
| `<module>/application/port/in/` | "Buttons" others can press on this module | `<module>/domain`, `shared/domain` | `adapter/`, JPA, HTTP/Web classes |
| `<module>/application/port/out/` | "Sockets" this module needs from outside (DB, Redis) | `<module>/domain`, `shared/domain` | `adapter/`, JPA, Spring Data, Redis |
| `<module>/application/service/` | Coordinators that wire ports + domain inside `@Transactional` | `domain`, `port/in`, `port/out`, other modules' `port/in` | Any `adapter/` (own or others') |
| `<module>/adapter/in/web/` | REST Controllers + JSON Request/Response DTOs | `port/in`, `shared/web`, Spring Web, Jackson | `application/service` directly, `adapter/out/`, JPA |
| `<module>/adapter/out/persistence/` | JPA `@Entity`, Spring Data repos, DB mappers | `port/out`, `domain`, Spring Data, JPA | `adapter/in/`, other modules' `adapter/` |
| `<module>/adapter/out/redis/` | Redis cache / token denylist implementations | `port/out`, `domain`, Spring Data Redis | `adapter/in/`, JPA |
