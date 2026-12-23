-- مایگریشن بهبود (بخش ۵ تمرین ۱۱)
-- افزودن Index ترکیبی برای جستجو و مرتب‌سازی گزارش تسویه روزانه روی settled_at و status

CREATE INDEX IF NOT EXISTS idx_settlement_transfers_settled_at_status
    ON settlement_transfers (settled_at, status);
