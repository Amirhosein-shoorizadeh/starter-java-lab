-- V4: پشتیبانی از وضعیت PENDING و نگهداری اثر انگشت یکتای درخواست برای تکرارناپذیری (Idempotency)

ALTER TABLE settlement_transfers
    ADD COLUMN request_hash VARCHAR(64);

ALTER TABLE settlement_transfers DROP CONSTRAINT chk_settlement_status;
ALTER TABLE settlement_transfers
    ADD CONSTRAINT chk_settlement_status
    CHECK (status IN ('PENDING', 'ACCEPTED', 'PROCESSING', 'SETTLED', 'FAILED', 'SETTLED_CONFIRMED'));
