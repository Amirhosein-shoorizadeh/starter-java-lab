# S5 Settlement Gateway

External settlement gateway service (SATNA / RTGS and PAYA / ACH) for LabBank, responsible for clearing instructions, interbank settlement execution, Kafka integration with S3 and S6, and daily settlement reporting.

## Architecture & Key Capabilities

- **REST API (with Bearer service-key auth via `ApiKeyFilter`):**
  - `POST /api/v1/clearing-instructions` — idempotent clearing instruction acceptance (`S3_TO_S5_CLEARING_KEY`)
  - `GET /api/v1/clearing-instructions/{transferId}` — clearing instruction status lookup (`S3_TO_S5_CLEARING_KEY`)
  - `GET /api/v1/settlement-reports` & `GET /api/v1/settlement-reports/transactions` — daily settlement reports (`OPERATOR_TO_S5_REPORT_KEY`)
  - `GET /health` & `GET /ready` — liveness and DB/Kafka readiness probes
- **Kafka Integration:**
  - **S3 Commands:** Consumes `lab.s3.s5.command.transfer.external.v3` and `lab.s3.s5.command.transfer.inquire.v3`; publishes `ExecuteExternalTransferResult.v3` and `InquireExternalTransferResult.v3` to `lab.s5.s3.event.operation-result.v3` via transactional outbox (`settlement_result_outbox`).
  - **S6 Reporting:** Publishes daily reports (`lab.s5.s6.report.daily.v1`) with persistent state in `settlement_daily_reports`, responds to inquiries (`lab.s6.s5.command.report.inquire.v1`), and confirms settled transfers on `ACCEPTED` results (`lab.s6.s5.event.report-result.v1`).
- **Concurrency & Reliability:** PostgreSQL `FOR UPDATE SKIP LOCKED` batch claiming across instances, optimistic attempt counters, transactional outbox, and signed S3 webhooks.

## Requirements

- JDK 17+ and Maven 3.9+
- Node.js 20+ (for `frontend`)
- Docker (for PostgreSQL, Kafka, and Testcontainers integration tests)

## Configuration

Copy `.env.example` to `.env` and set required secrets (`DB_PASSWORD`, `S3_TO_S5_CLEARING_KEY`, `OPERATOR_TO_S5_REPORT_KEY`, etc.).

Key environment variables:
- `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`
- `KAFKA_S3_BOOTSTRAP_SERVERS`, `KAFKA_S6_BOOTSTRAP_SERVERS`
- `S3_TO_S5_CLEARING_KEY`, `OPERATOR_TO_S5_REPORT_KEY`
- `RTGS_LATENCY_MS` (default `200`), `RTGS_TRANSIENT_RATE` (default `0.0`), `RTGS_FAILURE_RATE` (default `0.0`)

## Running Locally

```bash
docker compose up --build -d
```

Or run the backend directly:

```bash
mvn spring-boot:run
```

## Running Tests

Backend (requires Docker for PostgreSQL Testcontainers):
```bash
mvn test
```

Frontend:
```bash
cd frontend
npm test
```
