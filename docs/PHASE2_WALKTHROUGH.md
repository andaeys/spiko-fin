# `spiko-fin` — Phase 2 Checkpoint

## Checkpoint State
- **Git Branch**: `main`
- **Tags**: `phase-1-bootstrap` -> `phase-2-shared-kernel` -> `phase-2-checkpoint`
- **Checkpoint Record**: [CHECKPOINTS.md](file:///home/antigravity/spiko-fin/docs/CHECKPOINTS.md)

## Verified Running Stack (`docker compose ps`)
| Container | Status | Loopback Binding | Purpose |
| :--- | :--- | :--- | :--- |
| `spiko-fin-app` | `Up (healthy)` | `127.0.0.1:8080` | Spring Boot 4.1.3 / Kotlin 2.3 API (`200` on `/actuator/health` & `/swagger-ui/index.html`, `401 ApiResponse` on protected routes) |
| `spiko-fin-otel-lgtm` | `Up (healthy)` | `127.0.0.1:3000`, `4317-4318` | Grafana + Prometheus + Tempo + Loki (`200` on `/api/health`) |
| `spiko-fin-postgres` | `Up (healthy)` | `127.0.0.1:5432` | PostgreSQL 17 ACID database |
| `spiko-fin-redis` | `Up (healthy)` | `127.0.0.1:6379` | Redis 7 sliding-window rate limiter & cache |
| `spiko-fin-postgres-exporter` | `Up` | `127.0.0.1:9187` | PostgreSQL connections, cache hit, deadlocks, rollbacks |
| `spiko-fin-cadvisor` | `Up (healthy)` | `127.0.0.1:8081` | Container CPU % & RAM (`spiko-fin-app`, `spiko-fin-postgres`, `spiko-fin-redis`) |

## Verified Quality Gates (`./gradlew clean check bootJar`)
- **Automated Tests**: `60/60` passed (`0` failed, `0` skipped)
  - ArchUnit: `4/4`
  - Unit tests: `43/43`
  - WebMvc Slice tests: `9/9`
  - Testcontainers Integration tests: `4/4`
- **JaCoCo Coverage**:
  - `shared/domain`: `98.6%` (`341/346`)
  - `shared/idempotency`: `100.0%` (`30/30`)
  - `shared/observability`: `94.4%` (`101/107`)
  - `shared/config`: `92.6%` (`100/108`)
  - `shared/web`: `85.0%` (`255/300`)
- **Static Analysis**: Ktlint `0` violations, Detekt `0` issues.

## Ready for Phase 3
Next phase implements Flyway migrations `V1`–`V6` (with immutable double-entry ledger triggers), `IdempotencyService`, `OutboxEventPublisher`, and concurrency/immutability integration tests.
