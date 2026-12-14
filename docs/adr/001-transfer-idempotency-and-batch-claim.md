# ADR 001: PostgreSQL guards for idempotency and worker claims

## Status
Accepted for Session 10 implementation.

## Context
Multiple API instances may accept the same transfer simultaneously, and multiple workers may poll the same queue. An in-memory lock would not coordinate separate processes.

## Decision
Use the primary key on `settlement_transfers.id` as the transfer ID guard, retain the unique idempotency key, and insert with PostgreSQL `ON CONFLICT DO NOTHING`. Workers claim rows with `FOR UPDATE SKIP LOCKED`; a unique outbox constraint allows one durable result per transfer.

## Consequences
The guards work across instances. An identical instruction returns 202 with the existing ID even with a fresh key; a changed payload returns 409. Batch order is not strict. Kafka delivery remains at least once across a crash after send and before marking the outbox row delivered, so downstream consumers must deduplicate by message ID. See the [session report](../reports/session-10.md) for PostgreSQL test results.
