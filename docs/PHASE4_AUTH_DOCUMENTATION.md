# `spiko-fin` — Phase 4 Documentation: Authentication & Authorization Module (`auth`)

> **Scope**: Identity registration, Argon2id password hashing, stateless RS256 JWT authentication, rotating refresh tokens with family theft detection, instant Redis JTI logout revocation, RBAC route enforcement, and the `CashAccountProvisioningPort` cross-module seam for Phase 5.

---

## 1. High-Level Hexagonal Architecture & Phase 5 Seam

Phase 4 follows strict **Hexagonal (Ports & Adapters)** boundaries enforced automatically by `ArchitectureRulesTest` on every build:
- `auth.domain` is 100% pure Kotlin (zero Spring, JPA, Jackson, or Nimbus imports).
- `shared.config` stays decoupled from `auth` via `TokenDenylistLookup`.
- `auth` talks to `account` **only** through `account.application.port.in.CashAccountProvisioningPort`, allowing Phase 5 to replace the thin adapter with the full `CashAccountService` without changing a single line in `auth`.

```mermaid
flowchart LR
    Client["Web / Mobile / Postman"]

    subgraph Shared["shared Kernel"]
        SecCfg["SecurityConfig + JwtKeyConfig (RS256)"]
        CurUser["@CurrentUser / AuthenticatedUser"]
        DenylistLookup["TokenDenylistLookup (Interface)"]
        Sha["Sha256 + PersistableUuidEntity"]
    end

    subgraph AuthMod["auth Module (Hexagonal)"]
        Ctrl["adapter/in/web: AuthController + AuthDtos"]
        PortIn["application/port/in: Register/Login/Refresh/Logout/Me UseCases"]
        Svc["application/service: AuthService + JwtTokenProvider"]
        Domain["domain: User, Role, UserStatus, RefreshToken, AuthTokens"]
        PortOut["application/port/out: UserRepositoryPort, RefreshTokenPort, TokenDenylistPort"]
        JpaAdp["adapter/out/persistence: User & RefreshToken JPA Adapters"]
        RedisAdp["adapter/out/redis: RedisTokenDenylistAdapter"]
    end

    subgraph AccountSeam["account Module (Phase 5 Seam)"]
        AccPortIn["application/port/in: CashAccountProvisioningPort"]
        AccAdp["adapter/out/persistence: CashAccountProvisioningAdapter"]
    end

    PG[("PostgreSQL 17")]
    Redis[("Redis 7")]

    Client --> SecCfg --> Ctrl
    CurUser --> Ctrl
    Ctrl --> PortIn
    PortIn -. "implemented by" .-> Svc
    Svc --> Domain
    Svc --> PortOut
    Svc -- "allowed cross-module contract" --> AccPortIn
    JpaAdp -. "implements" .-> PortOut
    RedisAdp -. "implements" .-> PortOut
    PortOut -. "extends" .-> DenylistLookup
    SecCfg --> DenylistLookup
    AccAdp -. "implements" .-> AccPortIn
    JpaAdp --> PG
    AccAdp --> PG
    RedisAdp --> Redis
```

---

## 2. HTTP Edge & Security Filter Pipeline

Every request passes through a unified filter chain where **all** errors — including edge rate limits (`429`), invalid/revoked Bearer tokens (`401`), and RBAC rejections (`403`) — return the exact same `ApiResponse` JSON envelope with `requestId` and `traceId`.

```mermaid
flowchart LR
    Req["Incoming HTTP Request"] --> Corr["CorrelationIdFilter (X-Request-Id / MDC)"]
    Corr --> RL["RateLimitingFilter (Redis Lua Sliding Window, IP from remoteAddr)"]
    RL -- "Limit exceeded" --> E429["429 RATE_LIMIT_EXCEEDED + Retry-After"]
    RL -- "Allowed" --> Bearer["Spring Security BearerTokenAuthenticationFilter"]

    subgraph JWTCheck["NimbusJwtDecoder (RS256)"]
        Sig["1. RS256 Public Key Signature"] --> Exp["2. JwtTimestampValidator (ClockProvider)"]
        Exp --> Iss["3. JwtIssuerValidator (iss = spiko-fin)"]
        Iss --> Deny["4. JwtDenylistValidator (Redis JTI Lookup, Fail-Closed)"]
    end

    Bearer --> JWTCheck
    JWTCheck -- "Invalid / Expired / Revoked" --> E401["401 UNAUTHORIZED (RestAuthenticationEntryPoint)"]
    JWTCheck -- "Valid JWT" --> MDC["MdcUserContextFilter (MDC userId)"]
    MDC --> RBAC["URL RBAC + @EnableMethodSecurity"]
    RBAC -- "Role Denied" --> E403["403 FORBIDDEN (RestAccessDeniedHandler)"]
    RBAC -- "Authorized" --> MVC["AuthController (@CurrentUser) -> Use Cases"]
```

---

## 3. Core Flows (Visual Sequence Diagrams)

### 3.1 Investor Registration & Atomic Cash Wallet Provisioning
Registration creates the user (with Argon2id password hash), provisions a `0.0000 USD` `USER_CASH` row in `cash_accounts`, and persists the initial SHA-256-hashed refresh token inside **one single ACID transaction**. If any step fails, PostgreSQL rolls back all writes.

```mermaid
sequenceDiagram
    participant C as Client
    participant Ctrl as AuthController
    participant Svc as AuthService (@Transactional)
    participant Acc as CashAccountProvisioningPort
    participant PG as PostgreSQL 17

    C->>Ctrl: POST /api/v1/auth/register (email, password, fullName)
    Ctrl->>Svc: register(RegisterCommand)
    Svc->>Svc: Normalize email (lowercase) & validate inputs
    Svc->>PG: SELECT exists(email) FROM users
    alt Email already exists
        Svc-->>C: 409 RESOURCE_ALREADY_EXISTS
    else New email
        Svc->>Svc: Hash password with Argon2id (m=16MiB, t=2, p=1)
        Svc->>PG: INSERT INTO users (Persistable direct INSERT + flush)
        Svc->>Acc: provisionUserCashAccount(userId, "USD")
        Acc->>PG: entityManager.flush() + INSERT INTO cash_accounts (USER_CASH, 0.0000 USD, ACTIVE)
        Svc->>Svc: Sign RS256 Access JWT (15m) + Generate 256-bit Refresh Token
        Svc->>PG: INSERT INTO refresh_tokens (SHA-256 hash, new token_family_id)
        PG-->>Svc: COMMIT (atomic across users, cash_accounts, refresh_tokens)
        Svc-->>C: 201 Created (user, cashAccountId, currency=USD, tokens)
    end
```

### 3.2 Timing-Safe Login (Anti-Enumeration)
Whether an email does not exist, the password is wrong, or the account is `SUSPENDED`/`LOCKED`, the server executes Argon2id work and returns the exact same `401 UNAUTHORIZED` message (`"Invalid email or password."`) while logging the real reason internally via `AuditLogger`.

```mermaid
sequenceDiagram
    participant C as Client
    participant Svc as AuthService
    participant PG as PostgreSQL 17
    participant Audit as AuditLogger

    C->>Svc: POST /api/v1/auth/login (email, password)
    Svc->>PG: SELECT * FROM users WHERE email = lower(trim(email))
    alt User not found
        Svc->>Svc: Argon2id matches(password, DUMMY_ARGON2_HASH) [equalizes latency]
        Svc->>Audit: USER_LOGIN_FAILED (reason=USER_NOT_FOUND, masked email)
        Svc-->>C: 401 UNAUTHORIZED ("Invalid email or password.")
    else Password mismatch or status != ACTIVE
        Svc->>Audit: USER_LOGIN_FAILED (reason=BAD_PASSWORD | ACCOUNT_INACTIVE)
        Svc-->>C: 401 UNAUTHORIZED ("Invalid email or password.")
    else Active user & password valid
        Svc->>PG: INSERT INTO refresh_tokens (new token_family_id)
        Svc->>Audit: USER_LOGIN_SUCCESS (actorId, role)
        Svc-->>C: 200 OK (user, accessToken, refreshToken)
    end
```

### 3.3 Refresh Token Rotation & Theft / Replay Detection
Concurrent refresh requests on the same token serialize on a PostgreSQL row lock (`SELECT ... FOR UPDATE` with `SET LOCAL lock_timeout = '5000ms'`). If an already-revoked token is replayed, the entire `token_family_id` is immediately revoked and **committed** (`noRollbackFor = [TokenReuseDetectedException::class]`), killing the attacker's rotated session too.

```mermaid
sequenceDiagram
    participant C as Client / Attacker
    participant Svc as AuthService (@Transactional noRollbackFor=TokenReuseDetected)
    participant PG as PostgreSQL 17 (refresh_tokens)

    C->>Svc: POST /api/v1/auth/refresh (refreshToken = T1)
    Svc->>PG: SET LOCAL lock_timeout = '5000ms'
    Svc->>PG: SELECT * FROM refresh_tokens WHERE token_hash = sha256(T1) FOR UPDATE
    alt T1 is already revoked (Replay / Theft Detected!)
        Svc->>PG: UPDATE refresh_tokens SET revoked = true WHERE token_family_id = ? AND revoked = false
        PG-->>Svc: COMMIT family revocation (persisted despite 401!)
        Svc-->>C: 401 TOKEN_REUSE_DETECTED
    else T1 is valid & not expired
        Svc->>PG: UPDATE refresh_tokens SET revoked = true WHERE id = T1.id
        Svc->>PG: INSERT INTO refresh_tokens (T2, same token_family_id)
        PG-->>Svc: COMMIT
        Svc-->>C: 200 OK (new accessToken + rotated refreshToken T2)
    end
```

### 3.4 Instant Logout & Fail-Closed Redis JTI Denylist
Logout revokes the refresh session in PostgreSQL (with BOLA ownership verification when a specific `refreshToken` is provided) and writes the access token's `jti` into Redis with TTL equal to its remaining lifetime.

```mermaid
sequenceDiagram
    participant C as Client
    participant Ctrl as AuthController (@CurrentUser)
    participant Svc as AuthService
    participant PG as PostgreSQL 17
    participant Redis as Redis 7

    C->>Ctrl: POST /api/v1/auth/logout (Bearer JWT, optional refreshToken)
    Ctrl->>Svc: logout(userId, jti, expiresAt, refreshToken?)
    alt refreshToken provided
        Svc->>PG: SELECT ... FOR UPDATE by token_hash
        alt token.userId != jwt.userId (BOLA attempt)
            Svc-->>C: 403 FORBIDDEN
        else owned by caller
            Svc->>PG: UPDATE refresh_tokens SET revoked = true WHERE token_family_id = ?
        end
    else refreshToken omitted
        Svc->>PG: UPDATE refresh_tokens SET revoked = true WHERE user_id = ?
    end
    Svc->>Redis: SET spiko:auth:denylist:{jti} "1" EX remainingTtl
    Svc-->>C: 200 OK ({ "loggedOut": true })

    Note over C,Redis: Subsequent request with logged-out JWT
    C->>Redis: JwtDenylistValidator -> EXISTS spiko:auth:denylist:{jti}
    Redis-->>C: true (or Redis error -> fail-closed true) -> 401 UNAUTHORIZED
```

---

## 4. Database Schema (Tables Touched in Phase 4)

```mermaid
erDiagram
    users ||--o{ refresh_tokens : "owns sessions"
    users ||--o{ cash_accounts : "provisioned on register"

    users {
        uuid id PK "UUIDv7 (PersistableUuidEntity)"
        varchar email UK "Normalized lowercase, max 255"
        varchar password_hash "Argon2id PHC string"
        varchar full_name "Trimmed, 2..255"
        varchar role "INVESTOR | ADMIN | AUDITOR"
        varchar status "ACTIVE | SUSPENDED | LOCKED"
        timestamptz created_at
    }

    refresh_tokens {
        uuid id PK "UUIDv7 (PersistableUuidEntity)"
        uuid user_id FK "Indexed (idx_refresh_tokens_user_id)"
        uuid token_family_id "Indexed (idx_refresh_tokens_token_family_id)"
        varchar token_hash UK "64-char SHA-256 hex digest"
        boolean revoked "Default false"
        timestamptz expires_at
        timestamptz created_at
    }

    cash_accounts {
        uuid id PK "UUIDv7"
        uuid user_id FK "NULL for SYSTEM_* accounts"
        varchar account_type "USER_CASH on register"
        varchar currency "Default USD (ISO-4217)"
        numeric balance "NUMERIC(19,4), 0.0000 on register"
        varchar status "ACTIVE"
        bigint version "Optimistic lock (0)"
        timestamptz updated_at
    }
```

---

## 5. RBAC Authorization Matrix

Configured as defense-in-depth at the URL layer in `SecurityConfig` alongside `@EnableMethodSecurity` (`@PreAuthorize`):

| Route Pattern | Public | `INVESTOR` | `AUDITOR` | `ADMIN` |
| :--- | :---: | :---: | :---: | :---: |
| `/actuator/health/**`, `/swagger-ui/**`, `/v3/api-docs/**` | Allow | Allow | Allow | Allow |
| `POST /api/v1/auth/{register,login,refresh}` | Allow | Allow | Allow | Allow |
| `POST /api/v1/auth/logout`, `GET /api/v1/auth/me` | `401` | Allow | Allow | Allow |
| `/api/v1/accounts/**`, `/api/v1/orders/**`, `/api/v1/portfolio/**`, `/api/v1/ledger/**` | `401` | Allow | `403` | `403` |
| `/api/v1/admin/ledger/**` | `401` | `403` | Allow | Allow |
| `/api/v1/admin/**` | `401` | `403` | `403` | Allow |
| Any other route (fail-closed) | `401` | Authenticated | Authenticated | Authenticated |

---

## 6. REST API Quick Reference

| Method & Path | Auth | Success Status | Key Error Codes |
| :--- | :--- | :---: | :--- |
| `POST /api/v1/auth/register` | Public | `201 Created` | `400 VALIDATION_FAILED`, `409 RESOURCE_ALREADY_EXISTS`, `429 RATE_LIMIT_EXCEEDED` |
| `POST /api/v1/auth/login` | Public | `200 OK` | `400 VALIDATION_FAILED`, `401 UNAUTHORIZED`, `429 RATE_LIMIT_EXCEEDED` |
| `GET /api/v1/auth/me` | Bearer JWT | `200 OK` | `401 UNAUTHORIZED` |
| `POST /api/v1/auth/refresh` | Public | `200 OK` | `400 VALIDATION_FAILED`, `401 UNAUTHORIZED`, `401 TOKEN_REUSE_DETECTED` |
| `POST /api/v1/auth/logout` | Bearer JWT | `200 OK` | `401 UNAUTHORIZED`, `403 FORBIDDEN` (BOLA token mismatch) |

### Sample `201 Created` Response (`POST /api/v1/auth/register`)
```json
{
  "success": true,
  "data": {
    "user": {
      "id": "01a259fc-b727-71cb-bb65-e0823ed1192d",
      "email": "jane.investor@spiko.fin",
      "fullName": "Jane Investor",
      "role": "INVESTOR",
      "status": "ACTIVE",
      "createdAt": "2026-12-09T08:47:30.123Z"
    },
    "cashAccountId": "01a259fc-b765-762a-bd82-87fe9a34d979",
    "currency": "USD",
    "tokens": {
      "accessToken": "eyJhbGciOiJSUzI1NiIsImtpZCI6Ii4uLiJ9...",
      "refreshToken": "opaque-256-bit-base64url-token",
      "tokenType": "Bearer",
      "expiresInSeconds": 900
    }
  },
  "error": null,
  "meta": {
    "timestamp": "2026-12-09T08:47:30.456Z",
    "requestId": "req-01a259fc-...",
    "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",
    "pagination": null
  }
}
```

---

## 7. Security & Engineering Highlights

| Concern | Implementation |
| :--- | :--- |
| **Password Hashing** | Argon2id (`Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8()`), length capped `8..128` to prevent Argon2id DoS. |
| **RS256 Key Hygiene** | Fail-fast startup if RSA keys are missing or `< 2048` bits when `allow-ephemeral-key-generation=false` (default & `prod`); auto-generated in `local` and `test`. |
| **BOLA / IDOR Defense** | User identity is extracted exclusively from verified JWT `sub` via `@CurrentUser` (`AuthenticatedUser`), never from request parameters. |
| **Rate-Limit Hardening** | `RateLimitingFilter` keys strictly by `request.remoteAddr` (`server.forward-headers-strategy` defaults to `none`), preventing `X-Forwarded-For` spoofing on `/api/v1/auth/**`. |
| **Zero Secret / PII Leakage** | Custom `toString()` redaction on `User`, `RefreshToken`, `JwtProperties`, `RsaKeyMaterial`, commands, and DTOs, plus `SensitiveDataMasker` in `AuditLogger`. |
| **SQL Efficiency** | `PersistableUuidEntity` `@MappedSuperclass` eliminates redundant `SELECT` before `INSERT` for pre-assigned UUIDv7 primary keys. |
| **Deduplication** | Centralized `Sha256` utility (`shared/domain`), `PersistableUuidEntity` (`shared/persistence`), `SpikoWebMvcSliceSupportConfig`, `AuthTestFixtures`, and `BaseIntegrationTest.runConcurrently`. |

---

## 8. Verification Snapshot & Readiness for Phase 5

- **Pre-PR Gate (`.\scripts\pre-pr-review.ps1`)**: `ALL STAGE A CHECKS PASSED!`
- **Static Analysis & Architecture**: Ktlint `0` violations, Detekt `0` issues, ArchUnit `6/6` passed.
- **Automated Tests**: `117/117` passed (`0` failed, `0` skipped) — ArchUnit (`6`), Unit (`76`), WebMvc Slice (`17`), Testcontainers PostgreSQL 17 + Redis 7 Integration (`18`, including 5-thread concurrent refresh race and registration ACID rollback tests).
- **JaCoCo Line Coverage**: `auth/domain` `100.0%`, `auth/application/service` `99.0%`, `auth/adapter/out/redis` `100.0%`, `account/adapter/out/persistence` `100.0%`.

### Handoff to Phase 5 (`ledger` & `account`)
1. `account` already has its inbound `CashAccountProvisioningPort` contract under `com.spiko.fin.account.application.port.in`.
2. Downstream controllers in Phase 5 (`CashAccountController`, `LedgerController`) simply inject `@CurrentUser currentUser: AuthenticatedUser` to obtain the verified `UserId` with zero auth boilerplate.
3. `.gitignore` now anchors `/out/` at the repo root so all future hexagonal `port/out` and `adapter/out` packages are tracked cleanly in Git.
