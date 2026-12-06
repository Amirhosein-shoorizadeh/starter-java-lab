-- V5: پشتیبانی از وضعیت PENDING و نوع تسویه‌ی ACH برای پذیرش ورودی از Kafka

ALTER TABLE settlement_transfers DROP CONSTRAINT IF EXISTS chk_settlement_status;
ALTER TABLE settlement_transfers
    ADD CONSTRAINT chk_settlement_status
    CHECK (status IN ('PENDING', 'ACCEPTED', 'PROCESSING', 'SETTLED', 'FAILED', 'SETTLED_CONFIRMED'));

ALTER TABLE settlement_transfers DROP CONSTRAINT IF EXISTS chk_settlement_type;
ALTER TABLE settlement_transfers
    ADD CONSTRAINT chk_settlement_type
    CHECK (settlement_type IN ('SATNA', 'PAYA', 'RTGS', 'ACH'));

CREATE INDEX IF NOT EXISTS idx_settlement_transfers_type_status
    ON settlement_transfers (settlement_type, status, created_at);
