# `spiko-fin` — Git Worktree Development Workflow

This document is the canonical development workflow for **`spiko-fin`** from **Phase 4** through **Phase 8** (and ongoing maintenance), complementing [ARCHITECTURE_PLAN.md](./ARCHITECTURE_PLAN.md).

---

## Core Principles

1. **`main` is always green, releasable, and human-approved.**
   - Never commit directly to `main`.
   - Every change is developed in an isolated **Git Worktree** on its own branch, verified locally, auto-reviewed, pushed to `origin`, verified by GitHub Actions CI, and **reviewed, approved, and merged by a human maintainer on the GitHub website**.
2. **Strict Sequential Phase-by-Phase Worktrees.**
   - Execute one active feature worktree at a time (`Phase 4` → `Phase 5` → `Phase 6` → `Phase 7` → `Phase 8`), pausing after each phase for walkthrough, 4-Pillar Audit, and human PR approval on GitHub.
3. **Mandatory Pre-PR Auto-Review Before Shipping.**
   - Every PR passes both a **scripted pre-PR gate** (`scripts/pre-pr-review.ps1`) and an **independent AI diff review** over `git diff origin/main...HEAD` before pushing.

---

## End-to-End Worktree Lifecycle (Per Phase)

```mermaid
flowchart LR
    M1["main (always green)"] --> WT["1. Create Worktree + Branch (feat/phase-N-slug)"]
    WT --> DEV["2. Implement Domain -> App -> Adapters"]
    DEV --> T1["3. Tier 1 Fast Loop (ktlint + unit + ArchUnit < 5s)"]
    T1 --> T2["4. Tier 2 Full Gate (clean check + JaCoCo >= 90% + bootJar)"]
    T2 --> T3["5. Tier 3 Pre-PR Auto-Review (Script + Independent Diff Review + Smoke)"]
    T3 --> PR["6. Rebase onto origin/main + Push + Open GitHub PR"]
    PR --> CI["7. Tier 4 GitHub Actions CI + Human Approval & Merge on GitHub"]
    CI --> CLEAN["8. Pull main + Tag Checkpoint + Stop Gradle + Remove Worktree"]
    CLEAN --> M1
```

---

## Sequential Phase 4 → 8 Roadmap

Flyway migrations `V1`–`V6` and the `shared` kernel are already landed on `main` (Phase 3 baseline). Subsequent phases build strictly one worktree at a time:

```mermaid
flowchart LR
    P3["main: Phase 3 (phase-3-checkpoint)"] --> WF["plan_workflow_development"]
    WF --> P4["feat/phase-4-auth"]
    P4 --> P5["feat/phase-5-ledger-account"]
    P5 --> P6["feat/phase-6-product"]
    P6 --> P7["feat/phase-7-trading-portfolio"]
    P7 --> P8["chore/phase-8-release-hardening"]
```

### Cross-Phase Module Seams (Avoid Rework)
- **Phase 4 (`auth`) → Phase 5 (`account`)**: `AuthService.register()` atomically provisions a `0.0000 USD` `USER_CASH` row in `cash_accounts`. Place the inbound contract (`ProvisionCashAccountUseCase` / `CashAccountProvisioningPort`) under `com.spiko.fin.account.application.port.in` (implemented by a thin persistence adapter in Phase 4 and adopted by `account` in Phase 5) — or have `auth.adapter.out` bridge to `account.application.port.in` — so cross-module ArchUnit rules stay 100% green across both phases.
- **Phase 5 (`account`) → Phase 7 (`order`)**: Implement a reusable canonical lock-ordering helper (`cash_accounts` sorted by `account_id ASC`) in Phase 5 that Phase 7 extends with `portfolio_holdings` sorted by `(user_id, product_id) ASC`.
- **Shared-File Hotspots**: Keep edits to `ErrorCode.kt`, `DomainException.kt`, `FintechMetrics.kt`, `SecurityConfig.kt`, and `docs/CHECKPOINTS.md` small and additive.

---

## Naming, Directory & Tagging Conventions

| Artifact | Convention | Examples |
| :--- | :--- | :--- |
| **Primary Repo (`main`)** | Fixed path, always on `main` | `D:\Workspace\spiko-fin` |
| **Feature Worktree Path** | External worktree directory (never nested inside `D:\Workspace\spiko-fin`) | `C:\Users\Lenovo\.gemini\antigravity\worktrees\spiko-fin\<slug>` |
| **Feature Branches** | `feat/phase-<N>-<short-slug>` | `feat/phase-4-auth`, `feat/phase-5-ledger-account`, `feat/phase-6-product`, `feat/phase-7-trading-portfolio` |
| **Chore / Fix Branches** | `chore/<slug>` or `fix/<slug>` | `chore/phase-8-release-hardening`, `fix/jwt-denylist-ttl` |
| **Checkpoint Tags (on `main`)** | `phase-<N>-<slug>` + `v1.0.0` at Phase 8 | `phase-3-checkpoint`, `phase-4-auth`, `phase-5-ledger-account`, `phase-6-product`, `phase-7-trading-portfolio`, `v1.0.0` |
| **Commit Messages** | Conventional Commits | `feat(auth): implement RS256 JWT and refresh token rotation` |

---

## Four-Tier Quality & Pre-PR Auto-Review Pipeline

| Tier | When | Command / Action | Enforces |
| :--- | :--- | :--- | :--- |
| **Tier 1 — Fast Inner Loop** | During coding (< 5s, no Docker) | `.\gradlew.bat ktlintCheck test --tests "com.spiko.fin.unit.*" --tests "com.spiko.fin.ArchitectureRulesTest"` | Formatting, pure unit tests, Hexagonal + Centralized Rounding + Cross-Module ArchUnit rules |
| **Tier 2 — Pre-Merge Full Gate** | Before Auto-Review | `.\gradlew.bat clean check jacocoTestReport jacocoTestCoverageVerification bootJar` | Ktlint (0), Detekt (0), ArchUnit, Unit + Slice + Testcontainers Integration tests, JaCoCo >= 90% on `domain` & `application/service`, executable `bootJar` |
| **Tier 3 — Pre-PR Auto-Review & Smoke** | Before `git push` & opening PR | `.\scripts\pre-pr-review.ps1` + Independent AI Diff Review (`git diff origin/main...HEAD`) + local `bootRun` smoke + 4-Pillar Audit + walkthrough/checkpoint docs | Branch/rebase hygiene, secret & fintech anti-pattern diff scan, unbiased 4-Pillar review, live runtime verification |
| **Tier 4 — GitHub Actions CI & Human Approval** | After `git push` & PR open | `.github/workflows/ci.yml` + **Human approval & merge on GitHub website** | Reproducible Linux CI verification, archived reports, human gatekeeping on `main` |

### Pre-PR Auto-Review Checklist (Mandatory Before Pushing)
1. **Stage A — Scripted Gate**: Run `.\scripts\pre-pr-review.ps1` in the active worktree. It verifies:
   - Not on `main`, clean working tree, `git diff --check` clean, rebase status vs `origin/main`.
   - Zero forbidden sensitive files (`.env`, `*.pem`, `*.key`) or private key headers in the diff.
   - Zero fintech anti-patterns added under `src/main/**` (`println(`, `TODO(`, `Double`/`Float` in domain/DTOs, `@Transactional` missing `rollbackFor`).
   - Full Gradle verification (`clean check jacocoTestReport jacocoTestCoverageVerification bootJar`).
2. **Stage B — Independent AI Diff Review**:
   - Inspect `git diff origin/main...HEAD` in a fresh read-only reviewer context against the **4-Pillar Fintech Audit Rubric**:
     - **Security**: OWASP / BOLA ownership (`userId` from JWT only), RBAC annotations, secret/PII masking, zero stacktrace leakage.
     - **Performance & Concurrency**: Zero N+1 queries, index alignment, canonical pessimistic lock order, `lock_timeout`, lazy connections.
     - **Clean Code & Hexagonal/SOLID**: Domain purity, port contracts, immutable `val` modeling, error code exhaustiveness.
     - **Code Smells, Duplication & Tests**: Edge-case test coverage, rounding boundaries, rollback/concurrency tests.
   - Resolve every **Critical** and **High** finding and re-run `.\scripts\pre-pr-review.ps1` before pushing.
3. **Stage C — GitHub PR & Human Approval**:
   - Push the branch (`git push -u origin <branch>`) and open a Pull Request targeting `main` using `.github/pull_request_template.md`.
   - Wait for GitHub Actions `CI / verify` to pass.
   - **Human maintainer reviews, approves, and merges the PR on the GitHub website.**

---

## Step-by-Step PowerShell Playbook

### 1. Start a New Phase Worktree
```powershell
# From primary repo (D:\Workspace\spiko-fin)
git checkout main
git pull --ff-only origin main

# Create worktree & branch (example: Phase 4)
git worktree add -b feat/phase-4-auth "C:\Users\Lenovo\.gemini\antigravity\worktrees\spiko-fin\phase-4-auth" main
cd "C:\Users\Lenovo\.gemini\antigravity\worktrees\spiko-fin\phase-4-auth"
```

### 2. Develop & Verify (Inner Loop → Pre-PR Auto-Review)
```powershell
# Tier 1: Fast loop (no Docker required)
.\gradlew.bat ktlintCheck test --tests "com.spiko.fin.unit.*" --tests "com.spiko.fin.ArchitectureRulesTest"

# Tier 2 + Tier 3 Stage A: Scripted Pre-PR Auto-Review
.\scripts\pre-pr-review.ps1

# Optional local smoke test against shared Docker infra
.\gradlew.bat bootRun --args="--spring.profiles.active=local"
```

### 3. Rebase, Push & Open PR for Human Approval
```powershell
git fetch origin main
git rebase origin/main
.\scripts\pre-pr-review.ps1
git push -u origin feat/phase-4-auth
```
Open the PR on GitHub (`https://github.com/andaeys/spiko-fin/compare/main...feat/phase-4-auth?expand=1`), fill in the PR template checklist, wait for CI to turn green, and **approve & merge on the GitHub website**.

### 4. Post-Merge Tagging & Worktree Cleanup
```powershell
# Stop Gradle daemons inside the worktree first so Windows releases file locks
cd "C:\Users\Lenovo\.gemini\antigravity\worktrees\spiko-fin\phase-4-auth"
.\gradlew.bat --stop

# Sync main, tag checkpoint, and remove finished worktree
cd D:\Workspace\spiko-fin
git checkout main
git pull --ff-only origin main
git tag -a phase-4-auth -m "Phase 4: Authentication & Authorization Module"
git push origin phase-4-auth

git worktree remove "C:\Users\Lenovo\.gemini\antigravity\worktrees\spiko-fin\phase-4-auth"
git branch -d feat/phase-4-auth
git worktree prune
```

---

## Windows + Docker + Gradle Operational Rules

1. **Single Shared Docker Compose Stack**:
   - Run `docker compose up -d postgres redis otel-lgtm postgres-exporter cadvisor` **only from `D:\Workspace\spiko-fin`** (`main`), because `docker-compose.yml` binds fixed container names (`spiko-fin-*`) and loopback ports (`5433`, `6379`, `3000`, `4317`, `4318`, `8080`, `9187`, `8081`).
2. **Testcontainers Isolation**:
   - Running `.\gradlew.bat check` in any worktree spawns ephemeral PostgreSQL and Redis containers on dynamic ports — completely isolated from the local dev stack.
3. **Port Conflict Avoidance for `bootRun`**:
   - Stop `spiko-fin-app` container before running `.\gradlew.bat bootRun --args="--spring.profiles.active=local"` on `:8080`, or pass `--server.port=8082`.
4. **Windows File Lock Prevention**:
   - Always run `.\gradlew.bat --stop` in a worktree before `git worktree remove` so Gradle daemon handles don't block directory cleanup.
5. **Line Endings (`.gitattributes`)**:
   - `.gitattributes` enforces `LF` for `.kt`, `.kts`, `.sql`, `.yml`, `.sh`, `gradlew`, and `.md`, and `CRLF` for `.bat`/`.ps1` — preventing Ktlint and Docker shell-script breakage on Windows.
6. **JDK 21 Toolchain**:
   - Ensure `JAVA_HOME` points to JDK 21 in PowerShell sessions when running `.\gradlew.bat` directly (e.g., `$env:JAVA_HOME = "$env:USERPROFILE\.jdks\temurin-21.0.9"`). `scripts/pre-pr-review.ps1` auto-detects local JDK 21 installations automatically.

---

## Recommended GitHub Branch Protection (`main`)

In **GitHub → Repository Settings → Rules / Branches → `main`**, enable:
- **Require a pull request before merging** (note: in a solo-maintainer repo, GitHub does not let a PR author formally "Approve" their own PR — set required approvals to `0` while still requiring a PR + green `verify` CI + explicit human click on **Merge pull request**, or use a secondary reviewer account).
- **Require status checks to pass before merging**: select `verify` (from `.github/workflows/ci.yml`).
- **Require branches to be up to date before merging**.
- **Block force pushes and branch deletions**.
