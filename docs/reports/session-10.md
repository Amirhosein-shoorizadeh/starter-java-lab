# گزارش جلسه ۱۰ — تسویه (S5)

## ۱. بخش‌های بحرانی

[شرح بخش‌های بحرانی](../concurrency.md)

| بخش بحرانی | قاعده | تست | اجرای قرمز | اجرای سبز | سازوکار | ADR |
|---|---|---|---|---|---|---|
| پذیرش دستور | شناسه و بدنه یکسان با کلیدهای متفاوت: ده پاسخ ۲۰۲ و یک ردیف | `concurrentDifferentKeysForSameTransferReturnOneInstruction` | [CI شاخه آزمایش](https://github.com/Amirhosein-shoorizadeh/starter-java-lab/actions/runs/49319310564) | [۱۰ تکرار موفق](https://github.com/Amirhosein-shoorizadeh/starter-java-lab/actions/runs/49322815662) | کلید اصلی و `ON CONFLICT DO NOTHING` | [۰۰۱](../adr/001-transfer-idempotency-and-batch-claim.md) |
| برداشت دسته | دو Worker، ۱۰۰ دستور و یک نتیجه برای هر دستور | `concurrentWorkersClaimOneHundredCommandsExactlyOnce` | [CI شاخه آزمایش](https://github.com/Amirhosein-shoorizadeh/starter-java-lab/actions/runs/49319310564) | [۱۰ تکرار موفق](https://github.com/Amirhosein-shoorizadeh/starter-java-lab/actions/runs/49322815662) | `FOR UPDATE SKIP LOCKED` و Outbox تراکنشی | [۰۰۱](../adr/001-transfer-idempotency-and-batch-claim.md)، [۰۰۲](../adr/002-transactional-outbox.md) |

در کامیت آزمایش، بازپخش شناسه با کلید تازه موقتاً به ۴۰۹ تبدیل شد و قفل برداشت دسته حذف شد. هر دو تست شکست خوردند. پس از بازگرداندن سازوکارها، [CI سبز](https://github.com/Amirhosein-shoorizadeh/starter-java-lab/actions/runs/49322815662) هر سه تست هم‌زمانی را ۱۰ بار اجرا کرد: ۳۲ آزمون با دو آزمون تکمیلی، بدون شکست.

## ۲. دو نمونه از سرویس

`docker compose -f compose.yaml up --build -d --wait --wait-timeout 90`

اعتبارسنجی پیکربندی موفق بود؛ راه‌اندازی محلی پاسخ نداد. بنابراین شمارش پاسخ‌ها و نتیجه SQL ثبت نشد.

| بخش | تعداد برنامه‌ریزی‌شده | پاسخ‌ها | پرس‌وجوی بررسی | نتیجه |
|---|---|---|---|---|
| پذیرش دستور | ۲۰ (۱۰ برای هر نمونه) | ثبت نشد | `SELECT count(*) FROM settlement_transfers WHERE id = '<transfer-id>';` | اجرا نشد |
| برداشت دسته | ۱۰۰ دستور | ثبت نشد | `SELECT count(*), count(DISTINCT o.transfer_id) FROM settlement_result_outbox o JOIN settlement_transfers t ON t.id = o.transfer_id WHERE t.idempotency_key LIKE 's10-compose-batch-%';` | اجرا نشد |

## ۳. خطاهایی که دیدیم

| چه دیدیم | SQLSTATE | علت | اقدام |
|---|---|---|---|
| اتصال Maven به PostgreSQL محلی برقرار نشد | `08001` | JDBC نتوانست اتصال برقرار کند | تست PostgreSQL در CI با سرویس جداگانه اجرا می‌شود |
| راه‌اندازی Compose پاسخ نداد | — | علت مشخص نشد | پیکربندی با `docker compose config -q` بررسی شد |
| شمار ارسال‌های Producer آزمایشی در CI کمتر از ۱۰۰ بود | — | منشأ اختلاف تأیید نشد | آزمون جداگانهٔ برداشت دسته، ۱۰۰ نتیجهٔ پایدار Outbox و یک فراخوانی موتور برای هر دستور را بررسی کرد؛ تحویل Kafka تأیید نشده است |

## ۴. Idempotency-Key هم‌زمان

- Endpoint: `POST /api/v1/clearing-instructions`
- تست: `concurrentSameKeyRequestsReplayOneInstruction`.
- نتیجه: در هر ۱۰ تکرار CI، هر ۱۰ درخواست پاسخ ۲۰۲ با یک شناسه گرفتند و دقیقاً یک ردیف ذخیره شد.
- جلوگیری از اثر دوم: [درج شرطی و بازخوانی دستور](../../src/main/java/edu/softwarelab/starter/service/ClearingInstructionService.java#L70).

## ۵. فرانت‌اند

| آزمون | فرم | نتیجه | اثر در پایگاه‌داده |
|---|---|---|---|
| دوبار کلیک سریع | ثبت دستور | آزمون خودکار غیرفعال شدن دکمه موفق؛ اجرای دستی تأیید نشد | ثبت نشد |
| دو تب مرورگر | ثبت دستور با شناسه یکسان و مبلغ متفاوت | آزمون خودکار نمایش تعارض و بازخوانی وضعیت موفق؛ اجرای دستی تأیید نشد | ثبت نشد |
| پیام ۴۰۹ | ثبت دستور | «این شناسهٔ دستور قبلاً با اطلاعات متفاوت ثبت شده است.» | در انتظار تأیید دستی |
