-- مایگریشن بهبود (بخش ۵ تمرین ۱۱)
-- توجه: این فایل را فقط پس از اجرای خط مبنا (بخش ۳) و Commit کردن فرضیه (بخش ۴)
-- به مسیر src/main/resources/db/migration/V4__add_settlement_transfers_settled_at_status_idx.sql منتقل کنید.

CREATE INDEX IF NOT EXISTS idx_settlement_transfers_settled_at_status
    ON settlement_transfers (settled_at, status);
