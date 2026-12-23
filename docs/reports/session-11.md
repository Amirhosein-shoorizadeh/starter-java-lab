# گزارش جلسه ۱۱ — سرویس تسویه (S5 Settlement Gateway)

> جزئیات کامل در `docs/performance.md` است.

## ۱. نتیجه در یک جدول

| الزام | نرخ و حجم داده | p95 پیش | p95 پس | Throughput پیش و پس | وضعیت الزام |
|---|---|---|---|---|---|
| گزارش تسویه یک روز با ۵۰٬۰۰۰ دستور در `p95 < 5000 ms` | `RATE=1 req/s`، ۱٬۰۰۰٬۰۰۰ ردیف در ۲۰ روز (۵۰٬۰۰۰ ردیف/روز) | 59992.3 ms (Timeout در اجرای ۱؛ پیش از اشباع در Grafana: 1.99 s) | 625.9 ms (میانه ۳ اجرا؛ خطا 0.00%) | 0.9 req/s ← 1.0 req/s (`dropped = 0`) | برآورده شد |

## ۲. گلوگاه و بهبود در سه جمله

فرضیه این بود که نبود ایندکس روی ستون `settled_at` باعث `Parallel Seq Scan` روی ۱ میلیون ردیف و `External Merge Sort` در پرس‌وجوی گزارش روزانه می‌شود. شواهد `EXPLAIN (ANALYZE, BUFFERS)` (`171.484 ms`)، `pg_stat_statements` و `JFR Wall-Clock Flame Graph` (`docs/perf/profile-before.svg` با سهم ۱۶.۴٪ برای انتظار Hibernate/PostgreSQL) این گلوگاه را تأیید کردند. با افزودن Index ترکیبی `(settled_at, status)` در مایگریشن `V6__add_settlement_transfers_settled_at_status_idx.sql`، طرح اجرا به `Bitmap Index Scan` و `Parallel Bitmap Heap Scan` (`32.388 ms` بدون خواندن دیسک) تغییر یافت و سهم انتظار دیتابیس در `docs/perf/profile-after.svg` به ۱.۶٪ کاهش پیدا کرد.

لینک Commit فرضیه: [9c16d9f](https://github.com/Amirhosein-shoorizadeh/starter-java-lab/commit/9c16d9fddf88313783fc6b36152da4647da7e6f2)

لینک Pull Request بهبود: [PR #40](https://github.com/Amirhosein-shoorizadeh/starter-java-lab/pull/40)

## ۳. داشبورد و شواهد Profiling

- تصویر داشبورد Grafana حین آزمون (پیش و پس): `docs/perf/dashboard-before.png` و `docs/perf/dashboard-after.png`
- پروفایل Wall-Clock JFR (پیش و پس): `docs/perf/profile-before.svg` و `docs/perf/profile-after.svg`

## ۴. نگهبان CI

لینک یک اجرای سبز `perf-smoke`: [مشاهده اجرای سبز perf-smoke در GitHub Actions](https://github.com/Amirhosein-shoorizadeh/starter-java-lab/actions/runs/51354894849/job/158660910291?pr=40)

- **اصلاح CI و شبیه‌سازی محلی:** برای رفع خطای قفل ۳۰ ثانیه‌ای Surefire هنگام خروج JVM در GitHub Actions، متغیرهای `SETTLEMENT_WORKER_ENABLED=false` و `SETTLEMENT_OUTBOX_PUBLISHER_ENABLED=false` به مرحلهٔ Test در `.github/workflows/ci.yml` افزوده شد و تداخل مایگریشن `V4` (انتقال به `V6`) و پورت `3000` در `docker-compose.yml` برطرف گردید. اجرای محلی CI روی PostgreSQL 16 با `122` آزمون (`0` شکست، `4` آزمون قرارداد همسایه `Skipped`) و آزمون `perf-smoke` روی `perf/seed-ci.sql` (`151/151 checks` موفق، `p95 = 20 ms` زیر آستانه `15000 ms`) با موفقیت گذراند.

## ۵. فرانت‌اند

| مورد | پیش | پس |
|---|---|---|
| حجم Bundle اصلی (gzip، کیلوبایت) | `74.67 kB` (`index-CZpaHy-1.js`, `237.16 kB` خام) | `74.81 kB` (`index-CkT5QS0W.js`) + `1.53 kB` چانک تنبل `ClearingInstructionForm` (`React.lazy`) |
| امتیاز Performance در Lighthouse (Mobile) | **100** (شبیه‌سازی Chrome Mobile 4x CPU + Slow 4G: `FCP=1676ms`, `LCP=1676ms`, `CLS=0.0004`, `TBT=0ms`) | **100** (شبیه‌سازی Chrome Mobile 4x CPU + Slow 4G: `FCP=1548ms`, `LCP=1548ms`, `CLS=0.0004`, `TBT=0ms`) |
| فهرست طولانی با Cursor | — | صفحه اصلی (`frontend/src/App.tsx`، ریز تراکنش‌های تسویه با `useCursorList` روی `/api/v1/settlement-reports/transactions?limit=50` و دکمه «بیشتر») |
| درخواست زنجیره‌ای حذف‌شده | — | صفحه اصلی (`frontend/src/App.tsx`، حذف انتظار `/ready` پس از `/health` در `+107.9 ms` و اجرای موازی هر دو با `Promise.allSettled` در `+110.7 ms / +110.8 ms`) |

تصویر Waterfall شبکه (پیش و پس): `docs/perf/waterfall-before.png` و `docs/perf/waterfall-after.png`