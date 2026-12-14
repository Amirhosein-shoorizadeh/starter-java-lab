-- Session 10: durable one-result-per-transfer outbox.
-- settlement_transfers.id is the transfer_id and is already the primary-key
-- uniqueness guard, so this migration does not add a redundant unique index.
ALTER TABLE settlement_transfers
    ADD COLUMN causation_id UUID;

CREATE TABLE settlement_result_outbox (
    id UUID PRIMARY KEY,
    transfer_id UUID NOT NULL,
    payload TEXT NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    attempt_count INT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    processing_started_at TIMESTAMPTZ,
    delivered_at TIMESTAMPTZ,
    last_error VARCHAR(500),
    CONSTRAINT uq_settlement_result_outbox_transfer UNIQUE (transfer_id),
    CONSTRAINT fk_settlement_result_outbox_transfer FOREIGN KEY (transfer_id)
        REFERENCES settlement_transfers(id) ON DELETE CASCADE,
    CONSTRAINT chk_settlement_result_outbox_status
        CHECK (status IN ('PENDING', 'PROCESSING', 'DELIVERED'))
);

CREATE INDEX idx_settlement_result_outbox_pending
    ON settlement_result_outbox (status, created_at);
