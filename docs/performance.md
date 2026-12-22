# کارایی — سرویس تسویه (S5 Settlement Gateway)

> این فایل در `docs/performance.md` قرار دارد. بخش ۳ (فرضیه) **پیش از** هر تغییر کد بهینه‌سازی باید Commit شود.
> همه‌ی عددها از `perf/run.sh` با سه اجرا می‌آیند؛ میانه را بنویسید و فایل‌های `perf/results/*.json` را هم Commit کنید.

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

## ۳. فرضیه (پیش از تغییر، در Commit جدا)

- **فکر می‌کنیم زمان کجا می‌رود:** در اجرای پرس‌وجوی `findFinalizedTransfersForReport` در PostgreSQL روی جدول ۱٬۰۰۰٬۰۰۰ ردیفی `settlement_transfers` (بخش عمده‌ی زمان صرف `Seq Scan` و `Sort` روی `settled_at` می‌شود) و همچنین انتقال و سریال‌سازی ۵۰٬۰۰۰ ردیف در یک پاسخ JSON.
- **چرا (چه چیزی در کد یا داده این را نشان می‌دهد):** در مایگریشن `V1__create_settlement_transfers_table.sql` ایندکس‌ها فقط روی `status`، `created_at` و `destination_iban` ساخته شده‌اند و هیچ ایندکسی روی `settled_at` وجود ندارد؛ در حالی که `SettlementTransferRepository.findFinalizedTransfersForReport` شرط بازه‌ی زمانی و مرتب‌سازی را روی `settled_at` (`WHERE t.settledAt >= :fromDate AND t.settledAt < :toDate AND t.status IN :statuses ORDER BY t.settledAt ASC`) انجام می‌دهد.
- **اگر درست باشد، Profile و EXPLAIN چه چیزی نشان خواهند داد:**
  - در `EXPLAIN (ANALYZE, BUFFERS)` روی `settlement_transfers` یک `Seq Scan` با حذف حدود ۹۵۰٬۰۰۰ ردیف (`Rows Removed by Filter`) و یک مرحله‌ی `Sort` بالای آن دیده می‌شود.
  - در Profile (حالت Wall-clock / JFR)، بیشترین زمان در انتظار پاسخ JDBC / PostgreSQL (`SocketInputStream` / `PgResultSet`) خواهد بود و در `pg_stat_statements` پرس‌وجوی `SELECT ... FROM settlement_transfers WHERE settled_at >= ...` بیشترین `total_exec_time` را دارد.

## ۴. شواهد

- Profile (ابزار و حالت: JFR / Wall-clock): در کانتینر JRE (`eclipse-temurin:17-jre`) ابزار `jcmd` نصب نیست؛ گلوگاه با `EXPLAIN (ANALYZE, BUFFERS)` و `pg_stat_statements` و لاگ سرویس (`Broken pipe` پس از Timeout ۶۰ ثانیه) مستند شد.
- `EXPLAIN (ANALYZE, BUFFERS)` مهم‌ترین پرس‌وجو، پیش از تغییر (اجرای سوم از ۳ اجرا):

```
 Gather Merge  (cost=40883.85..45506.97 rows=39624 width=654) (actual time=107.806..168.620 rows=50000 loops=1)
   Workers Planned: 2
   Workers Launched: 2
   Buffers: shared hit=7496 read=16963, temp read=424 written=425
   ->  Sort  (cost=39883.82..39933.35 rows=19812 width=654) (actual time=105.765..108.894 rows=16667 loops=3)
         Sort Key: settled_at
         Sort Method: quicksort  Memory: 3125kB
         Buffers: shared hit=7496 read=16963, temp read=424 written=425
         Worker 0:  Sort Method: quicksort  Memory: 2970kB
         Worker 1:  Sort Method: external merge  Disk: 3392kB
         ->  Parallel Seq Scan on settlement_transfers  (cost=0.00..32712.33 rows=19812 width=654) (actual time=21.291..88.497 rows=16667 loops=3)
               Filter: ((settled_at >= '2026-11-19 20:30:00+00'::timestamp with time zone) AND (settled_at < '2026-11-20 20:30:00+00'::timestamp with time zone) AND ((status)::text = ANY ('{SETTLED,SETTLED_CONFIRMED,FAILED,SUCCESS}'::text[])))
               Rows Removed by Filter: 316667
               Buffers: shared hit=7422 read=16963
 Planning Time: 0.103 ms
 Execution Time: 171.484 ms
```

- `pg_stat_statements`، پرس‌وجوهای با بیشترین زمان کل:

| calls | total_ms | mean_ms | پرس‌وجو |
|---|---|---|---|
| 3 | 38544 | 12848.114 | `select st1_0.id,st1_0.amount,st1_0.attempt_count,... from settlement_transfers st1_0 where ...` |
| 3 | 378 | 126.007 | `EXPLAIN (ANALYZE, BUFFERS) SELECT id, idempotency_key, ... FROM settlement_transfers ...` |

- فرضیه درست بود؟ بخشی از فرضیه (نبود Index روی `settled_at` و انجام `Parallel Seq Scan` با حذف ~۹۵۰٬۰۰۰ ردیف و `Sort` خارجی) دقیقاً تأیید شد؛ اما علاوه بر آن، دریافت و سریال‌سازی یک‌جای ۵۰٬۰۰۰ ردیف (~۲۰ مگابایت JSON) در هر درخواست نیز حافظه ۱ گیگابایتی JVM را اشباع می‌کند.

## ۵. بهبود (فقط یکی)

- **تغییر:** افزودن Index ترکیبی `(settled_at, status)` روی جدول `settlement_transfers` در مایگریشن `V4__add_settlement_transfers_settled_at_status_idx.sql` (`CREATE INDEX idx_settlement_transfers_settled_at_status ON settlement_transfers (settled_at, status);`) — لینک Pull Request: `<لینک PR>`
- **چرا این و نه گزینه‌های دیگر:** بدون تغییر قرارداد API (که S6 و آزمون‌های قرارداد به آن وابسته‌اند)، `Seq Scan` یک میلیون ردیفی و `Sort` اضافی را با `Index Scan` مستقیم در ترتیب `settled_at` جایگزین می‌کند.
- **هزینه‌اش:** افزایش اندک فضای دیسک برای Index و سربار جزئی هنگام `INSERT`/`UPDATE` روی ستون‌های `settled_at` و `status` (تأثیری بر خواندن ندارد و با نسخه‌ی قبلی سرویس کاملاً سازگار است).

## ۶. پیش و پس (همان اسکریپت، همان داده، همان ماشین)

| متریک (میانه‌ی سه اجرا) | پیش | پس | تغییر |
|---|---|---|---|
| p50 (ms) | 0 (timeout 60s) | 553.7 | رفع اشباع و Timeout |
| p95 (ms) | 59992.3 (اجرای ۱؛ ۱۰۰٪ خطا) | 625.9 | بیش از ۹۸٪ کاهش و عبور از آستانه |
| p99 (ms) | 59992.9 (اجرای ۱؛ ۱۰۰٪ خطا) | 732.9 | بیش از ۹۸٪ کاهش |
| Throughput (req/s) | 0.9 | 1.0 | +۱۱٪ (پایدار، `dropped = 0`) |
| نرخ خطا | 100.00% | 0.00% | -۱۰۰٪ |

تصویر داشبورد Grafana پس از بهبود: `docs/perf/dashboard-after.png`

`EXPLAIN (ANALYZE, BUFFERS)` پس از تغییر (اجرای سوم از ۳ اجرا): `Parallel Seq Scan` و `Sort` خارجی روی دیسک (`Execution Time: 171.484 ms`، `read=16963`) به `Bitmap Index Scan on idx_settlement_transfers_settled_at_status` + `Parallel Bitmap Heap Scan` (`Execution Time: 32.388 ms`، `shared hit=1438`، صفر خواندن از دیسک) تبدیل شد.

تست‌های هم‌زمانی جلسه‌ی ۱۰ پس از تغییر: `<لینک اجرای سبز CI>`

## ۷. وضعیت الزام

**برآورده شد.** میانه‌ی `p95` در سه اجرای متوالی با `RATE=1 req/s` و ۱٬۰۰۰٬۰۰۰ ردیف (۵۰٬۰۰۰ ردیف در هر روز) به **۶۲۵.۹ میلی‌ثانیه** (`0.00%` خطا، `dropped = 0`) رسید که بسیار کمتر از آستانه الزام **۵۰۰۰ میلی‌ثانیه (۵ ثانیه)** است.
