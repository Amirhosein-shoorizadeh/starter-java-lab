# AGENTS.md

## What this repository is
LabBank Settlement Gateway (S5), one of six services of a teaching core-banking system.
Owns: `settlement_transfers`, `settlement_result_outbox`, `settlement_daily_reports` (RTGS/SATNA and PAYA/ACH clearing, settlement execution, outbox/webhook delivery, and daily settlement reports).
Does not own: customer accounts or ledger balances (S2), payment orchestration (S3), or risk/limit rules (S4); never compute them here.
API contracts: `openapi.yaml`, `AsyncApi/asyncapi_S3.yaml`, `AsyncApi/asyncapi_S6.yaml`.

## Commands
- Build: `mvn -B package -DskipTests`
- Tests: `mvn test` (needs Docker: yes, for PostgreSQL Testcontainers)
- Lint / compile warnings: `mvn -B -DskipTests -Dmaven.compiler.showWarnings=true -Dmaven.compiler.compilerArgs=-Xlint:all compile`
- Frontend: `cd frontend && npm ci && npm run lint && npm test && npm run build`
- Run locally: `docker compose -f docker-compose.yml up -d --build`

A change is done only when build, lint and all tests pass locally.

## Project rules
- Money is an integer number of rials (`int64` / `Long`), never float (GEN-03). Reject decimals (`accept-float-as-int=false`, `StrictLongDeserializer`).
- Errors are `application/problem+json` with a `code` (GEN-06).
- Every POST that changes data accepts `Idempotency-Key` (GEN-07); every outbound call has a timeout.
- Pass the incoming `X-Correlation-ID` on unchanged (GEN-08).
- Never log passwords, tokens or full national codes (GEN-11); keep `trace_id` and `correlation_id` in log patterns.
- Configuration only from environment variables (GEN-12).

## Workflow
- Branch and commit names: `feat/...` or `fix/...` with Conventional Commits (`fix:`, `feat:`, `test:`, `docs:`).
- One bug or story per pull request, about 400 changed lines or fewer.
- Write the failing test first, in its own commit. Never weaken an assertion to make a test pass.

## Never do
- Add, print or commit secrets, keys or tokens; never edit `.env`.
- Edit a database migration that is already merged; add a new one (`V9__...`).
- Disable, skip or delete tests, linters or CI steps.
- Change the API contract without telling the teams that call it.
- Run destructive commands (`docker compose down -v`, `git push --force`, dropping tables).

## Where things are
- `src/main/java/edu/softwarelab/starter/controller/`: HTTP handlers / controllers
- `src/main/java/edu/softwarelab/starter/service/`: business rules and state transitions
- `src/main/java/edu/softwarelab/starter/engine/`: RTGS/SATNA and PAYA/ACH settlement engines
- `src/main/java/edu/softwarelab/starter/consumer/` & `producer/`: Kafka listeners and producers
- `src/main/java/edu/softwarelab/starter/scheduler/`: batch worker, outbox/webhook publishers, cleanup, and daily report scheduler
- `src/main/java/edu/softwarelab/starter/repository/` & `src/main/resources/db/migration/`: persistence and Flyway migrations
- `docs/adr/`: architecture decisions; read before changing architecture
