-- وضعیت ارسال گزارش روزانه به S6 در دیتابیس نگهداری می‌شود تا در خطا یا خاموشی نیمه‌شب گم نشود.
CREATE TABLE settlement_daily_reports (
    business_date DATE PRIMARY KEY,
    report_id UUID NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    attempt_count INT NOT NULL DEFAULT 0,
    last_attempt_at TIMESTAMPTZ,
    sent_at TIMESTAMPTZ,
    confirmed_at TIMESTAMPTZ,
    last_error VARCHAR(500),
    CONSTRAINT chk_settlement_daily_reports_status
        CHECK (status IN ('PENDING', 'SENT', 'FAILED', 'CONFIRMED'))
);
