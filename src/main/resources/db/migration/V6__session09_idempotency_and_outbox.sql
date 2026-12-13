-- V6: جداول session 9 شامل idempotency_keys (GEN-07) و outbox (ارسال قابل‌اعتماد Webhook و رخدادها)
-- به علاوه ستون‌های external_reference و ledger_status روی settlement_transfers

CREATE TABLE IF NOT EXISTS idempotency_keys (
    key            TEXT        NOT NULL,
    operation      TEXT        NOT NULL,
    request_hash   TEXT        NOT NULL,
    status_code    INTEGER,
    response_body  JSONB,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (key, operation)
);

CREATE INDEX IF NOT EXISTS idempotency_keys_created_at
    ON idempotency_keys (created_at);

CREATE TABLE IF NOT EXISTS outbox (
    id              BIGSERIAL   PRIMARY KEY,
    event_id        UUID        NOT NULL UNIQUE,
    routing_key     TEXT        NOT NULL,
    payload         JSONB       NOT NULL,
    correlation_id  TEXT,
    attempt_count   INT         NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_error      TEXT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    published_at    TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS outbox_unpublished
    ON outbox (next_attempt_at, id)
    WHERE published_at IS NULL;

ALTER TABLE settlement_transfers
    ADD COLUMN IF NOT EXISTS external_reference VARCHAR(100),
    ADD COLUMN IF NOT EXISTS ledger_status      VARCHAR(30);
