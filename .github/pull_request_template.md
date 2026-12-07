## Summary

- **Phase / Scope**: <!-- e.g. Phase 4: Authentication & Authorization Module (`auth`) -->
- **Architecture Reference**: `docs/ARCHITECTURE_PLAN.md`
- **Workflow Reference**: `docs/DEVELOPMENT_WORKFLOW.md`

### Key Changes
- <!-- Bullet list of implemented modules, ports, adapters, migrations, or docs -->

---

## Pre-PR Auto-Review & Quality Gates

- [ ] **Stage A — Scripted Pre-PR Gate** (`.\scripts\pre-pr-review.ps1`) passed with zero errors
- [ ] **Tier 2 — Full Gradle Gate** (`.\gradlew.bat clean check jacocoTestReport jacocoTestCoverageVerification bootJar`) passed:
  - [ ] Ktlint: `0` violations
  - [ ] Detekt: `0` issues
  - [ ] ArchUnit: Hexagonal, Centralized Rounding & Cross-Module rules pass
  - [ ] Unit, Slice & Testcontainers Integration tests: `100%` passing
  - [ ] JaCoCo coverage >= `90%` on `**/domain/**` and `**/application/service/**`
- [ ] **Stage B — Independent AI Diff Review** over `git diff origin/main...HEAD` completed with `0` unresolved Critical/High findings

### Auto-Review Notes
- <!-- Summarize any findings resolved during Pre-PR Auto-Review -->

---

## Mandatory 4-Pillar Phase Audit

- [ ] **1. Security**: Input validation (`@Valid`), AuthN/AuthZ & BOLA ownership (`userId` from JWT), no hardcoded secrets, PII/token redaction, zero stacktrace/SQL leakage
- [ ] **2. Performance**: Zero N+1 queries, index alignment, bounded pessimistic lock scope & `lock_timeout`, lazy connections, cache invalidation correctness
- [ ] **3. Clean Code & SOLID**: Domain purity, cohesive ports/use cases, immutable `val` modeling, centralized `FinancialRounding`
- [ ] **4. Code Smells & Duplication**: Clean DRY boundaries, expressive Kotlin naming, comprehensive edge-case tests

---

## Documentation & Checkpoints

- [ ] `docs/CHECKPOINTS.md` updated (for phase PRs)
- [ ] `docs/PHASE<N>_WALKTHROUGH.md` added/updated (for phase PRs)
- [ ] Local `bootRun` smoke test verified (when applicable)

---

## Human Approval Gate

> **Human Maintainer Review Required**: This PR must be reviewed, approved, and merged by the human maintainer on the GitHub website once `CI / verify` is green.
