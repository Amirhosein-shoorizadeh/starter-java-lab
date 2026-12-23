# کارایی — سرویس تسویه (S5 Settlement Gateway)

> این فایل در `docs/performance.md` قرار دارد. بخش ۳ (فرضیه) **پیش از** هر تغییر کد بهینه‌سازی ثبت و بررسی شد.
> عددهای کارایی بک‌اند از `perf/run.sh` با سه اجرا می‌آیند؛ میانه گزارش شده و فایل‌های `perf/results/*.json` در مخزن ذخیره شده‌اند.

## ۱. الزام و شرایط آزمون

| مورد | مقدار |
|---|---|
| الزام (شناسه و متن) | هدف تمرین ۱۱ (S5): گزارش تسویه‌ی یک روز با پنجاه هزار دستور در صدک ۹۵ کمتر از ۵ ثانیه (۵۰۰۰ میلی‌ثانیه). |
| Endpoint | `GET /api/v1/settlement-reports?date={id}` |
| نرخ درخواست و مدت | ۱ درخواست در ثانیه (`RATE=1`)، ۳ دقیقه (`DURATION=3m`)، پس از ۳۰ ثانیه گرم‌کردن (`WARMUP=30s`) |
| Threshold در k6 | `p(95)<5000` (`P95_MS=5000`) |
| حجم داده | ۱٬۰۰۰٬۰۰۰ ردیف در جدول `settlement_transfers` در ۲۰ روز (۵۰٬۰۰۰ ردیف در هر روز)؛ اسکریپت: `perf/seed.sql` |
| منابع | `cpus: "2"` و `mem_limit: 1g` برای `service` و `postgres` در `docker-compose.yml` |
| ماشین | Windows، اتصال به برق، Docker Desktop (WSL2) |
| همسایه‌ها (فقط S3 و S6) | ندارد (S5 گزارش را از پایگاه‌داده‌ی خودش می‌خواند) |
| دستور اجرا | `bash perf/run.sh k6/get.js 3 -e NAME=baseline -e BASE_URL=http://service:8085/api/v1 -e 'PATH_TEMPLATE=/settlement-reports?date={id}' -e IDS=data/dates.txt -e RATE=1 -e P95_MS=5000` |

## ۲. خط مبنا (پیش از هر تغییر)

| متریک | اجرای ۱ | اجرای ۲ | اجرای ۳ | میانه |
|---|---|---|---|---|
| p50 (ms) | 0 (timeout) | 0 (timeout) | 0 (timeout) | 0 (timeout) |
| p95 (ms) | 59992.3 | 0 (timeout) | 0 (timeout) | 0 (timeout 60s) |
| p99 (ms) | 59992.9 | 0 (timeout) | 0 (timeout) | 0 (timeout 60s) |
| Throughput (req/s) | 0.8 | 0.9 | 0.9 | 0.9 |
| نرخ خطا | 100.00% | 100.00% | 100.00% | 100.00% |
| dropped_iterations | 45 | 32 | 32 | 32 |

> توضیح خط مبنا: در `RATE=1 req/s`، سرویس با ۱ گیگابایت حافظه و ۲ هسته در همان ثانیه‌های ابتدایی اشباع می‌شود؛ درخواست‌ها به Timeout ۶۰ ثانیه‌ای k6 می‌رسند (`p95 = 59992.3 ms` در اجرای ۱) و در Grafana پیش از اشباع کامل، `p95 = 1.99 s` و `p99 = 2.12 s` ثبت شده است.

تصویر داشبورد Grafana حین خط مبنا: `docs/perf/dashboard-before.png`

## ۳. فرضیه (پیش از تغییر)

- **فکر می‌کنیم زمان کجا می‌رود:** در اجرای پرس‌وجوی `findFinalizedTransfersForReport` در PostgreSQL روی جدول ۱٬۰۰۰٬۰۰۰ ردیفی `settlement_transfers` (بخش عمده‌ی زمان صرف `Seq Scan` و `Sort` روی `settled_at` می‌شود) و همچنین انتقال و سریال‌سازی ۵۰٬۰۰۰ ردیف در یک پاسخ JSON.
- **چرا (چه چیزی در کد یا داده این را نشان می‌دهد):** در مایگریشن `V1__create_settlement_transfers_table.sql` ایندکس‌ها فقط روی `status`، `created_at` و `destination_iban` ساخته شده‌اند و هیچ ایندکسی روی `settled_at` وجود ندارد؛ در حالی که `SettlementTransferRepository.findFinalizedTransfersForReport` شرط بازه‌ی زمانی و مرتب‌سازی را روی `settled_at` (`WHERE t.settledAt >= :fromDate AND t.settledAt < :toDate AND t.status IN :statuses ORDER BY t.settledAt ASC`) انجام می‌دهد.
- **اگر درست باشد، Profile و EXPLAIN چه چیزی نشان خواهند داد:**
  - در `EXPLAIN (ANALYZE, BUFFERS)` روی `settlement_transfers` یک `Seq Scan` با حذف حدود ۹۵۰٬۰۰۰ ردیف (`Rows Removed by Filter`) و یک مرحله‌ی `Sort` بالای آن دیده می‌شود.
  - در Profile (حالت Wall-clock / JFR)، انتظار و پردازش پرس‌وجوی Hibernate/PostgreSQL سهم چشمگیری از زمان اجرای درخواست خواهد داشت و در `pg_stat_statements` پرس‌وجوی `SELECT ... FROM settlement_transfers WHERE settled_at >= ...` بیشترین `total_exec_time` را دارد.

## ۴. شواهد

*در مرحله بعد پس از ثبت فرضیه تکمیل می‌شود.*
