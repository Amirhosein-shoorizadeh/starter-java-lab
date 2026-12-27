-- Session 12: signed webhook delivery to S3, tracked separately from the Kafka delivery.
-- Rows that already exist are not replayed (SKIPPED); new rows start as PENDING.
ALTER TABLE settlement_result_outbox
    ADD COLUMN webhook_status VARCHAR(20) NOT NULL DEFAULT 'SKIPPED',
    ADD COLUMN webhook_attempt_count INT NOT NULL DEFAULT 0,
    ADD COLUMN webhook_next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    ADD COLUMN webhook_delivered_at TIMESTAMPTZ,
    ADD COLUMN webhook_last_error VARCHAR(500);

ALTER TABLE settlement_result_outbox ALTER COLUMN webhook_status SET DEFAULT 'PENDING';

CREATE INDEX idx_settlement_result_outbox_webhook
    ON settlement_result_outbox (webhook_next_attempt_at)
    WHERE webhook_status = 'PENDING';
