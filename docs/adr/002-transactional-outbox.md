# ADR 002: Publish settlement results through a transactional outbox

## Status
Accepted for Session 10 implementation.

## Context
A database commit followed by a direct Kafka send can lose the result if the process stops between those operations. Sending while holding the database transaction keeps locks open across a network call and still cannot atomically commit both systems.

## Decision
Persist one deterministic result event in `settlement_result_outbox` in the same transaction that finalizes the transfer. A separate scheduled publisher claims rows with `SKIP LOCKED`, commits its claim, sends to Kafka outside the transaction, then records delivery in a new transaction.

## Consequences
Transfer finalization and result creation are atomic in PostgreSQL. Delivery is at least once if a process stops after Kafka accepts the event but before the outbox row is marked delivered; consumers must deduplicate by `message_id`. Stale claims are retried after their lease expires.
