# Pre-Release Security & CVE Audit Report (`v1.0.0` Readiness)

- **Branch**: `fix/pre-release-security-audit`
- **Baseline**: `e2b982a` (`origin/main`, merged Phase 8 PR #7)
- **Date**: `2027-01-02`
- **Version Status**: `build.gradle.kts` remains `0.1.0-SNAPSHOT` (release tag `v1.0.0` pending human PR approval & merge)
- **Audit Method**: 4-track read-only parallel swarm audit (`cve-auditor`, `crypto-auditor`, `bizlogic-auditor`, `edge-auditor`) + independent cross-check/deduplication (`audit-verifier`) + user-approved remediation + Stage A full gate + multi-stage Docker build + Stage B 4-Pillar diff review

---

## 1. Executive Security Verdict

**Verdict: `GO` for `v1.0.0` PR Review & Release Tagging** *(upgraded from initial pre-patch `No-Go`)*

All approved **Must-Fix Before `v1.0.0`** items (`F-01`–`F-18` across dependency CVEs, container/CI supply-chain pinning, rate-limiting & Argon2id resilience, JWT hardening, fintech business-logic invariants, concurrency locking, `V8` ledger immutability, idempotency lifecycle, SQLState error masking, log-injection sanitization, HTTP body size limits, and production config fail-safes) have been patched and verified:
- **Stage A (`.\scripts\pre-pr-review.ps1`)**: **PASS** — Ktlint `0`, Detekt `0`, ArchUnit `6/6`, **331/331** tests (`0` failed, `0` errors, `0` skipped) across **56** suites (+36 new security regression tests vs Phase 8 baseline), **95.4%** overall JaCoCo line coverage (`5234/5488`, `>= 90%` gate green on `domain` & `application/service`), executable `bootJar` built cleanly.
- **Multi-Stage Docker Build (`spiko-fin:security-audit`)**: **PASS** — pinned `eclipse-temurin:21.0.13.1_2-{jdk,jre}-alpine@sha256:...` digests, `apk upgrade --no-cache` applied (`musl 1.2.6-r5`, `openssl 3.5.10-r0`, `libcurl 8.23.0-r0`), non-root `uid=1001(spiko)`, read-only `-r--r----- root:spiko /app/spiko-fin.jar` *(image built from `089d0e3`; subsequent `135f454` changes only 4 lines inside `ProductPersistenceAdapter.findByIdForShare` and passed `bootJar` + Stage A)*.
- **Stage B 4-Pillar Diff Review**: Initial review caught **B-1** (`F-11` Hibernate L1 cache staleness in `ProductPersistenceAdapter.findByIdForShare`); fixed in `32e71b0` + `135f454` with a deterministic Testcontainers regression test and cleared in Stage B re-review.

### User-Approved Design Decisions Applied
| Item | Decision |
|---|---|
| **Scope (A1)** | All 5 Must-Fix groups (`F-01`–`F-18`) + regression security tests + `docs/SECURITY_RELEASE_AUDIT.md` |
| **F-02 (A2)** | Both `RoundingMode.UP` fee floor (`0.0001` min for `feeBps > 0`) **and** `1.0000` min `SELL` notional (exempting full position close-out) |
| **F-03 (A3)** | `10,000,000.0000` per transaction / `100,000,000.0000` per `USER_CASH` account (+ explicit SQLState `22003` mapping) |
| **F-01 (A4)** | Bounded in-memory per-instance fallback limiter for `auth` bucket on Redis error + Argon2id `Semaphore` bulkhead (`503` on exhaustion) |
| **F-10 (A5)** | Return `403 FORBIDDEN` for non-admin access to suspended product `/{id}` and `/{id}/prices` (consistent with `GET /api/v1/products?status=SUSPENDED`) |

---

## 2. CVE Matrix (Before → After)

| CVE ID | Package | Before | CVSS / Sev | Reachable at Baseline? | After (`fix/pre-release-security-audit`) | Status |
|---|---|---|---|---|---|---|
| **CVE-2026-114938** ("Java4Shell") | `eclipse-temurin:21-jre-alpine` | Floating tag | **8.1 HIGH** (v4: **9.2 CRIT**) | Conditional (AVX-512 VBMI x86-64) | `eclipse-temurin:21.0.13.1_2-jre-alpine@sha256:5d7689f47d670aca766b9503a70bccc2d73b4eb9221ae8f714ae958313c4ce70` (`Temurin-21.0.13.1+2-LTS`) | **PATCHED** |
| **CVE-2026-142547** | `tools.jackson.core:jackson-core` | `3.1.8` | **5.3 MED** | **Yes** (`ByteQuadsCanonicalizer` JSON DoS) | `3.1.10` (`extra["jackson-bom.version"]` override; SB `4.1.4` only shipped `3.1.9`) | **PATCHED** |
| **CVE-2026-142546** / **150521** | `tools.jackson.core:jackson-databind` | `3.1.8` | **5.9 / 5.6 MED** | No (polymorphic `@JsonTypeInfo` unused) | `3.1.10` | **PATCHED** |
| **CVE-2026-134843** / **134845** / **134841** | `org.postgresql:postgresql` | `42.7.14` | **7.5 / 7.4 / 8.1 HIGH** | Conditional (`43`, `45`); No (`41`) | `42.7.15` (via Spring Boot `4.1.4` BOM) + `sslmode=verify-full` default in `prod` | **PATCHED** |
| **CVE-2026-133442** | `org.hibernate.orm:hibernate-core` | `7.4.15.Final` | **8.8 HIGH** | No (MySQL/MariaDB only) | `7.4.18.Final` (via Spring Boot `4.1.4` BOM) | **PATCHED** |
| **CVE-2026-116830** / **116600** / **118436** / **121649** | `tomcat-embed-{core,websocket}` | `11.0.27` | **7.5 HIGH / 5.3 MED** | No (default config) | `11.0.30` (via Spring Boot `4.1.4` BOM) | **PATCHED** |
| **CVE-2025-14813** / **CVE-2026-5598** / **CVE-2026-0636** | `org.bouncycastle:bcprov-jdk18on` | `1.80` | **7.5 HIGH / 5.3 MED** | No (Argon2id only) | `1.84` | **PATCHED** |
| **CVE-2026-159123** / **159126** | `org.apache.commons:commons-lang3` | `3.20.0` | **7.5 HIGH / 5.3–9.1** | No (`springdoc` downgrade) | `3.22.0` (`extra["commons-lang3.version"]` override) | **PATCHED** |
| **CVE-2026-107891** | Alpine `musl` | Floating | **8.1 HIGH** | Conditional | `apk upgrade --no-cache` (`musl 1.2.6-r3 -> 1.2.6-r5`) | **UPGRADED** |
| **CVE-2026-107496** / **92386** | Alpine `openssl` / `curl` | Floating | **5.9 MED / Low–8.1** | No | `apk upgrade --no-cache` (`openssl 3.5.10-r0`, `libcurl 8.23.0-r0`) | **UPGRADED** |
| **CVE-2025-49844** ("RediShell") + **CVE-2026-23479/25243/25589/23631** | `redis:7-alpine` (`docker-compose.yml`) | Floating | **10.0 CRIT / 7.7 HIGH** | Dev-only compose (`127.0.0.1`) | External managed Redis `>= 7.4.12` with auth + TLS required for prod | **DOCUMENTED** |
| **CVE-2026-6460** (+ `6473`/`6637`/`6638`) | `postgres:17-alpine` (`docker-compose.yml`) | Floating | **8.8 HIGH** | Dev-only compose (`127.0.0.1`) | External managed PostgreSQL `>= 17.12` with auth + TLS required for prod | **DOCUMENTED** |
| **CVE-2026-19880** / **104721** | `ch.qos.logback:logback-classic` | `1.5.38` | **6.3 MED** | No (`SiftingAppender` unused) | Unchanged (unreachable; monitor `1.6.x` BOM) | **UNREACHABLE** |
| **CVE-2026-129482** | `com.squareup.okhttp3:okhttp` | `5.3.2` | **4.8 MED** | No (`CertificatePinner` unused) | Unchanged (unreachable transitive OTel sender) | **UNREACHABLE** |

*Additional upgrades via Spring Boot `4.1.4` BOM:* `io.netty:netty-common` `4.2.20.Final` → `4.2.22.Final`. *Already clean at baseline:* Spring Framework `7.0.11`, Spring Security `7.1.3`, Log4j API `2.25.5`, Nimbus JOSE+JWT `10.9.1`, OpenTelemetry `2.28.1-alpha`, SnakeYAML `2.6`. *Excluded N/A:* `CVE-2026-123158` (`sshd` absent).

---

## 3. Prioritized Findings & Resolution Table (`F-01`–`F-27`)

### Fixed Before `v1.0.0` (`F-01`–`F-18`)

| ID | Sev | Finding | Resolution / Commit | Regression Test(s) |
|---|---|---|---|---|
| **F-01** | **HIGH** | Fail-open Redis rate limiting on `/api/v1/auth/**` + no Argon2id bulkhead | `34f564d` — Added VT-safe `BoundedInMemoryRateLimiter` (`ReentrantLock` + LRU `10_000`) for `auth` fallback on Redis error; added `BoundedPasswordEncoder` (`Semaphore`, `503` on exhaustion). | `RateLimiterAndObservabilityTest`, `JwtKeyConfigAndValidatorTest` |
| **F-02** | **HIGH** | Zero-fee micro-`SELL` rounding evasion | `dd7ba54` — `FinancialRounding.calculateFee` uses `RoundingMode.UP` (`>= 0.0001` for `feeBps > 0`); `OrderExecutionService` enforces `MIN_SELL_NOTIONAL = 1.0000` on partial sells (full close-out exempt). | `FinancialRoundingTest`, `PricingCalculatorTest`, `OrderExecutionServiceTest` |
| **F-03** | **HIGH** | Single-account deposit saturation DoS of `SYSTEM_CASH_CLEARING` | `dd7ba54`, `34f564d` — `@DecimalMax("10000000.0000")` + service cap; `100_000_000.0000` `USER_CASH` balance cap in `CashAccount.credit`; explicit SQLState `22003` → `500` mapping. | `CashAccountDomainTest`, `CashAccountServiceTest`, `CashAccountControllerWebMvcTest`, `GlobalExceptionHandlerTest` |
| **F-04** | **HIGH** | Mutable container image tags & missing digests | `51d0712` — Pinned `Dockerfile` builder/runtime to `eclipse-temurin:21.0.13.1_2-{jdk,jre}-alpine@sha256:...`, removed `\|\| true`, added `apk upgrade --no-cache`, expanded `.dockerignore`. | Verified via `docker build` + `docker run` inspection |
| **F-05** | **MED** | JWT clock-skew vs Redis JTI denylist TTL gap | `34f564d` — Explicit `JwtTimestampValidator(clockSkewSeconds = 30)`; `AuthService.logout` adds `clockSkew` buffer to denylist TTL. | `JwtKeyConfigAndValidatorTest`, `AuthServiceTest` |
| **F-06** | **MED** | Missing `aud` claim emission & validation | `34f564d` — Added `spiko.security.jwt.audience` (`spiko-fin-api`), emitted in `JwtTokenProvider`, validated by `JwtClaimValidator("aud")` in `JwtKeyConfig`. | `JwtTokenProviderTest`, `JwtKeyConfigAndValidatorTest` |
| **F-07** | **MED** | Authenticated-caller key override bypasses `ip:` rate limit on public auth routes | `34f564d` — Forced `"ip:$remoteIp"` on `POST /api/v1/auth/{register,login,refresh}` even when Bearer JWT is sent; kept `user:<sub>` for `/logout` & `/me`. | `EdgeSecurityRegressionWebMvcTest`, `RateLimiterAndObservabilityTest` |
| **F-08** | **MED** | Percent-encoded path bypass in `RateLimitingFilter.normalizePath()` | `34f564d` — Decodes via `ServletRequestPathUtils.parseAndCache` + per-segment `UriUtils.decode` (stripping `;matrix`, collapsing slashes). | `EdgeSecurityRegressionWebMvcTest`, `RateLimiterAndObservabilityTest` |
| **F-09** | **MED** | Redis key-cardinality / OOM couples rate limiting with fail-closed JTI denylist | `34f564d` — Added `RateLimiter.evaluateLocal`; unauthenticated `ip:` requests on non-`/api/v1/auth` paths bypass Redis (bounded in-memory limiter). | `RateLimiterAndObservabilityTest`, `EdgeSecurityRegressionWebMvcTest` |
| **F-10** | **MED** | Product-status read bypass on `/{id}` & `/{id}/prices` | `dd7ba54` — `ProductController` rejects non-`ACTIVE` products with `403 FORBIDDEN` for non-admin callers on both endpoints. | `ProductControllerWebMvcTest` |
| **F-11** | **MED** | Order execution TOCTOU on `currentNav`, `feeBps`, and `status` | `dd7ba54`, `32e71b0`, `135f454` — Added `GetProductUseCase.getAuthoritativeProductForShare` (`PostgresLockTimeout` + `entityManager.detach` to avoid L1 staleness/`StaleObjectStateException` + `PESSIMISTIC_READ` / `FOR SHARE`) before `cash_accounts` locks. | `OrderExecutionServiceTest`, `TradingConcurrencyAndAtomicityIntegrationTest` (`getAuthoritativeProductForShare refreshes L1-cached product after concurrent NAV and status update`), `FullSystemStressIntegrationTest` |
| **F-12** | **MED** | No holding fast-fail before global singleton locks on `SELL` | `dd7ba54`, `089d0e3` — Lock-free `findHoldingUnitsOrNull` before `settleSell()`, using scalar JPQL projection `SELECT h.units` to prevent Hibernate L1 cache staleness before `FOR UPDATE`. | `OrderExecutionServiceTest`, `TradingConcurrencyAndAtomicityIntegrationTest`, `FullSystemStressIntegrationTest` |
| **F-13** | **MED** | Ledger immutability trigger (`V3`) bypassed by `TRUNCATE` | `dd7ba54`, `089d0e3` — Added Flyway `V8__harden_ledger_truncate_immutability.sql` (`BEFORE TRUNCATE` statement triggers on `ledger_transactions` & `ledger_entries`). | `FullSystemStressIntegrationTest` (`ledger_entries` & `ledger_transactions CASCADE`) |
| **F-14** | **MED** | `IdempotencyRepository.tryClaim()` lacks `PostgresLockTimeout` + expiry/cleanup gap | `dd7ba54` — Calls `PostgresLockTimeout.apply(entityManager)` before `tryClaim`; rejects expired keys in `replayOrReject`; added `deleteExpiredBatch` + conditional `IdempotencyCleanupJob`. | `IdempotencyServiceTest` |
| **F-15** | **MED** | Persistence adapters mask non-`23505` DB errors as `409` | `34f564d`, `dd7ba54`, `565caf2` — Unified `SqlStateExtractor` (`IdentityHashMap`, max depth 16); `UserPersistenceAdapter` & `ProductPersistenceAdapter` translate only `23505`; `GlobalExceptionHandler` maps non-`23505` non-null SQLStates to `500`. | `UserPersistenceAdapterAndSqlStateTest`, `ProductPersistenceAdapterTest`, `GlobalExceptionHandlerTest` |
| **F-16** | **MED** | Unsanitized user/request inputs in audit, error & dev logs | `34f564d`, `dd7ba54`, `51d0712` — Added `SensitiveDataMasker.sanitizeForLog` (strips ANSI + `[\r\n\t\p{Cntrl}]`); applied in `AuditLogger`, `RestAuthenticationEntryPoint`, `RestAccessDeniedHandler`, `GlobalExceptionHandler`, `CashAccountService`, and `!prod` Logback pattern. | `SensitiveDataMaskerTest`, `EdgeSecurityRegressionWebMvcTest`, `CashAccountServiceTest` |
| **F-17** | **MED** | Missing Tomcat/JSON body limits & `prod` TLS/auth fail-safes | `51d0712`, `34f564d` — Added Tomcat limits in `application.yml`, `RequestBodySizeLimitFilter` (`413 PAYLOAD_TOO_LARGE` for `Content-Length` & streaming), `sslmode=verify-full` + Redis TLS defaults in `application-prod.yml`, and `ProductionSecurityConfigValidator` (blank DB/Redis password & missing JWT key fail-fast). | `ProductionSecurityConfigValidatorTest`, `EdgeSecurityRegressionWebMvcTest`, `GlobalExceptionHandlerTest` |
| **F-18** | **MED** | Supply-chain hardening: CI pins, Gradle wrapper SHA, BOM skew | `51d0712` — Pinned GitHub Actions to 40-char SHAs + `persist-credentials: false` + `retention-days: 14`; added `distributionSha256Sum` in `gradle-wrapper.properties`; aligned `spring-boot:4.1.4`, `jackson-bom:3.1.10`, `bcprov:1.84`, `commons-lang3:3.22.0`; fixed inaccurate doc claims in `ARCHITECTURE_PLAN.md` & `PHASE8_RELEASE_AUDIT.md`. | `.\gradlew.bat --version`, Stage A full gate, `ci.yml` YAML validation |

### Acceptable / Documented Risk (Post-`v1.0.0` Backlog)

| ID | Sev | Item | Rationale / Production Requirement |
|---|---|---|---|
| **F-19** | **LOW** | Local-dev `docker-compose.yml` (Redis no auth, anonymous Grafana Admin, privileged `cadvisor`) | Strictly `127.0.0.1` local-dev only. Production deployments must supply managed PostgreSQL `>= 17.12` & Redis `>= 7.4.12` (separate instances/eviction policies for JTI denylist vs rate limiting) with auth & TLS. |
| **F-20** | **LOW** | Additional headers (`CSP`, `Permissions-Policy`, explicit `HSTS`) | Stateless JSON API; configure HSTS at TLS-terminating reverse proxy and consider `CSP: default-src 'none'; frame-ancestors 'none'` post-`v1.0.0`. |
| **F-21** | **LOW** | `GlobalExceptionHandler.handleDomainException` forwards `ex.message`/`details` on `5xx` | No current `5xx` `DomainException` carries sensitive internals; mask on `>= 500` in next hardening pass. |
| **F-22** | **LOW** | Argon2id `m=16384 KiB` (OWASP min `19456 KiB`) & service-layer login length guard | DTO `@Size(max=128)` active on HTTP; consider bumping to `19456 KiB` with matching dummy hash post-`v1.0.0`. |
| **F-23** | **LOW** | Idempotency `operation`/`description` scoping, reconciliation currency SQL check, `MAX_FEE_BPS`, ISO-4217 set check | Low-risk hardening items queued for post-`v1.0.0` backlog. |
| **F-24** | **LOW** | Partial-sell cost-basis drift, unbounded `page` offset, `/reconcile` rate limit | Partial-sell drift (`<= 0.0001`/sell, exact on close-out) already documented in [PHASE7_TRADING_PORTFOLIO_DOCUMENTATION.md](./PHASE7_TRADING_PORTFOLIO_DOCUMENTATION.md). |
| **F-25** | **LOW** | Auth/crypto/masking minor gaps (`/register` `409` oracle, logout `403`/Redis-in-TX, RSA startup sign+verify probe, `KEY_VALUE_SECRET_REGEX`) | Accepted API contract / defense-in-depth backlog (logout Redis-in-TX previously accepted in Phase 8 #14). |
| **F-26** | **LOW** | Jackson `BigDecimal` exponent deserializer & non-HTTP `CashAccountService` scale guard | HTTP path protected by Jackson 3 `StreamReadConstraints` + `@Digits`. |
| **F-27** | **INFO** | Pre-release deps (`opentelemetry-logback-appender:2.28.1-alpha`, `redis-authx-core:0.1.1-beta2`), `RateLimitProperties` `init` bounds, `patch-index.sh` dev script, `gradle.lockfile`/SBOM | Track GA releases and add CI SBOM/Trivy/OSV/gitleaks in post-`v1.0.0` CI roadmap. |

---

## 4. Verification Evidence

### 4.1 Stage A Full Gate (`.\scripts\pre-pr-review.ps1` on `135f454`)
- **Result**: **ALL STAGE A CHECKS PASSED** (`BUILD SUCCESSFUL in 3m 38s`, `18/18` tasks executed)
- **Git / Diff / Secret / Anti-Pattern Checks**: Branch hygiene PASS, `git diff --check` PASS, secret/key scan PASS, `println`/`TODO`/`Double`/`Float`/`@Transactional` guard PASS
- **Static Analysis & Formatting**: Ktlint `0`, Detekt `0`, ArchUnit `6/6`
- **Tests**: **331/331 passed** (`0` failed, `0` errors, `0` skipped) across **56** suites (Testcontainers PostgreSQL 17 + Redis 7)
- **JaCoCo Coverage**: **95.4%** overall line coverage (`5234/5488`), **77.8%** branch coverage (`846/1087`), `jacocoTestCoverageVerification` (`>= 90%` on `domain` & `application/service`) **PASS**
- **Real Concurrency Bugs Caught & Fixed**:
  1. `089d0e3`: `PortfolioService.findHoldingUnitsOrNull()` polluted Hibernate L1 cache inside the active transaction (`F-12`); switched to scalar JPQL projection (`SELECT h.units`).
  2. `32e71b0` + `135f454`: Stage B review (`B-1`) caught L1 cache staleness in `ProductPersistenceAdapter.findByIdForShare()` (`F-11`); new regression test also caught `StaleObjectStateException` when calling `refresh()` after versioned `PESSIMISTIC_READ`, fixed by calling `entityManager.detach` before `findByIdForShare`.

### 4.2 Multi-Stage Docker Build (`spiko-fin:security-audit`)
- **Builder Base**: `eclipse-temurin:21.0.13.1_2-jdk-alpine@sha256:c07bb82e004a166b5d3d63b84ad70e2e822f228505e2e0c0b8dfdc2890d22f13`
- **Runtime Base**: `eclipse-temurin:21.0.13.1_2-jre-alpine@sha256:5d7689f47d670aca766b9503a70bccc2d73b4eb9221ae8f714ae958313c4ce70`
- **Image Digest**: `sha256:253f4ebf8d92c1682d7a665c64a459d06878f98ce951c2471078810fc986e7a5` (`424,753,309` bytes)
- **Runtime Verification**:
  - `id`: `uid=1001(spiko) gid=1001(spiko) groups=1001(spiko)`
  - `/app`: `drwxr-x--- root spiko`
  - `/app/spiko-fin.jar`: `-r--r----- root spiko` (`98,660,756` bytes)
  - `java -version`: `Temurin-21.0.13.1+2 (build 21.0.13.1+2-LTS)`
  - Upgraded Alpine packages: `musl 1.2.6-r5`, `openssl 3.5.10-r0`, `libcrypto3/libssl3 3.5.10-r0`, `curl/libcurl 8.23.0-r0`

### 4.3 Commit Stack (`origin/main..HEAD`)
- `51d0712` `chore(security): upgrade vulnerable deps, pin image/CI digests, harden prod config`
- `34f564d` `fix(auth,edge): harden rate limiting, JWT aud/skew, body limits, SQLState & log sanitization`
- `dd7ba54` `fix(fintech): harden fee floor, caps, product RBAC, lock DAG, V8 truncate trigger & idempotency`
- `565caf2` `refactor(shared,product): reuse IdentityHashMap SqlStateExtractor across persistence adapters`
- `089d0e3` `fix(portfolio,test): avoid L1 cache staleness in SELL fast-fail and probe TRUNCATE CASCADE`
- `c563cdf` `docs(security): add pre-release security and CVE audit report`
- `32e71b0` `fix(product): refresh entity under FOR SHARE lock to prevent L1 cache staleness`
- `135f454` `fix(product): detach L1-cached entity before FOR SHARE lock`
