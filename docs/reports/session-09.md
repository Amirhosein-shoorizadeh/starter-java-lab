# گزارش جلسه ۹ — S5 (سامانه تسویه / Settlement Gateway)

## ۱. سیاست ارتباط

لینک: [docs/resilience.md](../resilience.md)

## ۲. دو سناریوی خرابی

### سناریو ۱: S3 خاموش است (توقف سرویس دریافت‌کننده‌ی Webhook و روشن شدن مجدد)
- **اجرا:** با اجرای `docker compose -f docker-compose.s09.yml up -d` سرویس‌ها بالا آمدند، سپس همسایه با `docker compose -f docker-compose.s09.yml stop s3-stub` متوقف شد و درخواست `POST http://127.0.0.1:8085/api/v1/clearing-instructions` (مبلغ `1500000` ریال، `X-Correlation-ID: s09-scen1-corr-001`) ارسال شد؛ پس از بررسی `outbox` و لاگ‌ها، سرویس همسایه با `docker compose -f docker-compose.s09.yml start s3-stub` مجدداً روشن شد.
- **انتظار:** پذیرش دستور تسویه در S5 نباید متوقف شود؛ پس از نهایی شدن تسویه، پیام Webhook در جدول `outbox` با `published_at = NULL` بماند و رله با Backoff تلاش کند تا پس از روشن شدن S3، Webhook با همان شناسه‌ی رخداد تحویل شود.
- **مشاهده:**
  - پاسخ `POST /api/v1/clearing-instructions`: کد `HTTP 202` در `253 ms` با وضعیت `ACCEPTED` (`instruction_id: d22234dd-7c41-4206-a3a1-7027e158f5bc`).
  - در زمان توقف S3، وضعیت دستور به `SETTLED` رسید و در جدول `outbox` ردیف `id=1` با `event_id=de3b45d1-6483-4c69-ad87-442a58401188` و `published_at = NULL` ثبت شد.
  - چند خط لاگ واقعی سرویس با `X-Correlation-ID=s09-scen1-corr-001`:
    ```text
    2026-12-06T23:35:45.468Z  INFO 1 --- [0.0-8085-exec-4] e.s.s.s.ClearingInstructionService      : Clearing instruction accepted: instruction_id=d22234dd-7c41-4206-a3a1-7027e158f5bc, ref=STL-D22234DD, type=RTGS, amount=1500000, X-Correlation-ID=s09-scen1-corr-001
    2026-12-06T23:35:45.630Z  INFO 1 --- [pool-1-thread-1] e.s.s.s.SettlementFinalizationTxService : Finalized transfer d22234dd-7c41-4206-a3a1-7027e158f5bc as SETTLED and queued outbox webhook event_id=de3b45d1-6483-4c69-ad87-442a58401188, X-Correlation-ID=s09-scen1-corr-001
    2026-12-06T23:35:49.823Z  WARN 1 --- [   scheduling-1] e.s.s.resilience.ResilientHttpExecutor  : Outbound HTTP attempt: destination=S3-payment-webhook, url=http://s3-stub:8083/api/v1/settlement-callbacks, attempt=1/3, result=CONNECTION_ERROR, X-Correlation-ID=s09-scen1-corr-001
    2026-12-06T23:35:50.134Z  WARN 1 --- [   scheduling-1] e.s.starter.service.WebhookOutboxRelay  : Outbox webhook delivery deferred (will retry in 1s): outbox_id=1, event_id=de3b45d1-6483-4c69-ad87-442a58401188, code=SERVICE_UNAVAILABLE, X-Correlation-ID=s09-scen1-corr-001
    2026-12-06T23:35:51.636Z  WARN 1 --- [   scheduling-1] e.s.starter.service.WebhookOutboxRelay  : Outbox webhook delivery deferred (will retry in 8s): outbox_id=1, event_id=de3b45d1-6483-4c69-ad87-442a58401188, code=SERVICE_UNAVAILABLE, X-Correlation-ID=s09-scen1-corr-001
    2026-12-06T23:36:11.492Z  INFO 1 --- [   scheduling-1] e.s.s.resilience.ResilientHttpExecutor  : Outbound HTTP attempt: destination=S3-payment-webhook, url=http://s3-stub:8083/api/v1/settlement-callbacks, attempt=1/3, result=HTTP_200, X-Correlation-ID=s09-scen1-corr-001
    2026-12-06T23:36:11.499Z  INFO 1 --- [   scheduling-1] e.s.starter.service.WebhookOutboxRelay  : Outbox webhook delivered: outbox_id=1, event_id=de3b45d1-6483-4c69-ad87-442a58401188, status=200, X-Correlation-ID=s09-scen1-corr-001
    ```
  - پس از روشن شدن S3، ستون `published_at` در جدول `outbox` پر شد (`2026-12-06 23:36:11.496+00`) و Stub پیام را با همان `event_id` دریافت و ثبت کرد.
- **اصلاح:** در اجرای اولیه روی کانتینر `eclipse-temurin:21-jre`، خطای راه‌اندازی `No implementation of the random number generator algorithm "L32X64MixRandom" is available` در `SettlementEngineConfig` رخ داد (به دلیل نبود ماژول `jdk.random` در JRE کانتینر) که به `new SecureRandom()` اصلاح شد.

### سناریو ۲: راه‌اندازی مجدد S5 وسط پردازش دستور تسویه
- **اجرا:** ابتدا شبیه‌ساز با `PUT /api/v1/simulator/config` روی `{"delay_ms": 5000}` تنظیم شد؛ سپس درخواست `POST http://127.0.0.1:8085/api/v1/clearing-instructions` (مبلغ `2200000` ریال، `X-Correlation-ID: s09-scen2-corr-002`) ارسال شد و ۱٫۵ ثانیه بعد (وقتی دستور در وضعیت `PROCESSING` بود) دستور `docker compose -f docker-compose.s09.yml restart service` اجرا گردید.
- **انتظار:** هیچ دستور تسویه‌ای با ری‌استارت وسط کار گم نشود؛ پس از بالا آمدن مجدد S5، تراکنش گیرکرده در `PROCESSING` بازیابی، نهایی و Webhook آن به S3 ارسال شود.
- **مشاهده:**
  - پاسخ `POST`: کد `HTTP 202` در `19 ms` با `instruction_id=a9556cb3-c37f-4db5-b485-9efced05548f` و وضعیت `ACCEPTED`.
  - پیش از ری‌استارت: `GET /api/v1/clearing-instructions/a9556cb3-c37f-4db5-b485-9efced05548f` کد `HTTP 200` و وضعیت `PROCESSING` برگرداند.
  - پس از ری‌استارت: `GET /api/v1/clearing-instructions/a9556cb3-c37f-4db5-b485-9efced05548f` کد `HTTP 200` و وضعیت `SETTLED` برگرداند و S3 Stub مبلغ را یک‌بار Capture کرد.
  - لاگ‌های واقعی بازیابی و تحویل پس از ری‌استارت:
    ```text
    2026-12-06T23:35:55.073Z  INFO 1 --- [0.0-8085-exec-7] e.s.s.s.ClearingInstructionService      : Clearing instruction accepted: instruction_id=a9556cb3-c37f-4db5-b485-9efced05548f, ref=STL-A9556CB3, type=RTGS, amount=2200000, X-Correlation-ID=s09-scen2-corr-002
    2026-12-06T23:36:11.137Z  WARN 1 --- [           main] e.s.s.s.SettlementRecoveryScheduler     : Recovered 1 in-flight PROCESSING transfers on startup
    2026-12-06T23:36:11.469Z  INFO 1 --- [           main] e.s.s.s.SettlementFinalizationTxService : Finalized transfer a9556cb3-c37f-4db5-b485-9efced05548f as SETTLED and queued outbox webhook event_id=bbbb3ada-339a-4c9f-98f1-bc3f416bc7f2, X-Correlation-ID=s09-scen2-corr-002
    2026-12-06T23:36:12.011Z  INFO 1 --- [   scheduling-1] e.s.s.resilience.ResilientHttpExecutor  : Outbound HTTP attempt: destination=S3-payment-webhook, url=http://s3-stub:8083/api/v1/settlement-callbacks, attempt=1/3, result=HTTP_200, X-Correlation-ID=s09-scen2-corr-002
    2026-12-06T23:36:12.015Z  INFO 1 --- [   scheduling-1] e.s.starter.service.WebhookOutboxRelay  : Outbox webhook delivered: outbox_id=2, event_id=bbbb3ada-339a-4c9f-98f1-bc3f416bc7f2, status=200, X-Correlation-ID=s09-scen2-corr-002
    ```
- **اصلاح:** متدهای `recoverStuck` و `retryPending` از قبل وجود داشتند اما در راه‌اندازی سرویس فراخوانی نمی‌شدند و شرط `processing_started_at < cutoff` نیز حالت `NULL` یا تازه شروع‌شده در ری‌استارت را پوشش نمی‌داد؛ `SettlementRecoveryScheduler` و پشتیبانی از بازیابی فوری در `SettlementTransferRepository.releaseStuck` اضافه شدند.

## ۳. رخداد

- **نام رخداد و مسیر Webhook (S5):** رخدادهای `ClearingSettled` و `ClearingRejected` (کلید جدول `outbox`: `webhook.s3.settlement-callback`) که از طریق Webhook به مسیر `POST /api/v1/settlement-callbacks` سرویس S3 با سرآیند `X-LabBank-Event-Id` ارسال می‌شوند.
- **یک پیام واقعی (از جدول `outbox` در اجرای Compose):**

```json
{
  "event_id": "de3b45d1-6483-4c69-ad87-442a58401188",
  "event_type": "ClearingSettled",
  "event_version": 1,
  "occurred_at": "2026-12-06T23:35:45.622051963Z",
  "producer": "settlement",
  "correlation_id": "s09-scen1-corr-001",
  "aggregate_id": "d22234dd-7c41-4206-a3a1-7027e158f5bc",
  "data": {
    "instruction_id": "d22234dd-7c41-4206-a3a1-7027e158f5bc",
    "transaction_id": "d22234dd-7c41-4206-a3a1-7027e158f5bc",
    "external_reference": "STL-D22234DD",
    "destination_iban": "IR430120000000000000000001",
    "amount": 1500000,
    "currency": "IRR",
    "settlement_type": "RTGS",
    "status": "SETTLED",
    "failure_code": null,
    "failure_reason": null,
    "settled_at": "2026-12-06T23:35:45.622052Z"
  }
}
```

- **آزمون مخصوص تیم شما (بخش ۴ برای S5):** در تست خودکار `WebhookOutboxIntegrationTest`، سرور WireMock طوری تنظیم شد که دو بار اول کد `503` و بار سوم `200` بدهد؛ `WebhookOutboxRelay` هر سه تلاش را با Backoff و با سرآیند `X-LabBank-Event-Id` کاملاً یکسان ارسال کرد و پس از دریافت `200` ردیف `outbox` را منتشرشده علامت زد. در آزمون دستی Compose نیز با توقف `s3-stub` و ثبت دستور تسویه، ردیف `outbox` با `published_at = NULL` باقی ماند و پس از روشن کردن مجدد `s3-stub` به‌صورت خودکار با همان `event_id` تحویل داده شد.

## ۴. طراحی Idempotency

- **Endpointهای پذیرنده‌ی `Idempotency-Key`:** `POST /api/v1/clearing-instructions` (الزامی طبق GEN-07؛ همچنین در کلاینت‌های خروجی `S3WebhookClient` و `LedgerClient` ارسال می‌شود و مصرف‌کننده‌ی کافکا نیز با `operation_id` و `transaction_id` روی `settlement_transfers` یکتاسازی می‌کند).
- **محل و مدت نگهداری کلید:** جدول `idempotency_keys` در PostgreSQL (مهاجرت `V6__session09_idempotency_and_outbox.sql`) با کلید اصلی مرکب `(key, operation)` و ستون‌های `request_hash` (SHA-256 بدنه‌ی متعارف)، `status_code`، `response_body` (`JSONB`) و `created_at`. کلیدها دست‌کم ۲۴ ساعت نگه داشته می‌شوند و متد زمان‌بندی‌شده‌ی `IdempotencyKeyStore.purgeExpiredKeys` ردیف‌های قدیمی‌تر از `IDEMPOTENCY_TTL_HOURS` (حداقل ۲۴ ساعت) را پاک می‌کند.
- **رقابت هم‌زمان و جلوگیری از اثر دوم:** کل ثبت اولیه در یک `@Transactional` داخل `ClearingInstructionService.submitInstruction` اجرا می‌شود که ابتدا `IdempotencyKeyStore.tryClaim` دستور اتمیک `INSERT INTO idempotency_keys(key, operation, request_hash) VALUES (?, ?, ?) ON CONFLICT (key, operation) DO NOTHING` را اجرا می‌کند. درخواست اول ردیف را قفل می‌کند، رکورد `settlement_transfers` را می‌سازد و با `complete(...)` مقدار `status_code` و `response_body` را ثبت و Commit می‌کند. درخواست هم‌زمان دوم روی قفل ردیف کلید اصلی در PostgreSQL منتظر Commit درخواست اول می‌ماند، سپس `ON CONFLICT DO NOTHING` مقدار `0` برمی‌گرداند و پس از تطبیق `request_hash` دقیقاً همان پاسخ ذخیره‌شده را برمی‌گرداند (یا در صورت تفاوت بدنه، با `409 IDEMPOTENCY_KEY_REUSED` رد می‌شود)؛ تست ۸ ترد هم‌زمان در `ClearingInstructionIdempotencyTest` ایجاد تنها یک رکورد را تأیید می‌کند.

## ۵. جایی که Timeout یعنی «نمی‌دانم»

- **فراخوانی:** ارسال Webhook نتیجه‌ی تسویه به S3 در `S3WebhookClient.sendSettlementWebhook` (`POST /api/v1/settlement-callbacks` با مهلت `S3_TIMEOUT_MS=700ms`) و همچنین فراخوانی ثبت سند در S2 در `LedgerClient.postSettlementEntry` (`POST /api/v1/entries` با مهلت `LEDGER_TIMEOUT_MS=700ms`).
- **وضعیت ذخیره‌شده بعد از Timeout:** در ارسال Webhook به S3، ردیف جدول `outbox` در وضعیت `published_at = NULL` باقی می‌ماند (هرگز فرض نمی‌شود S3 پیام را نگرفته یا تسویه باید برگشت بخورد) و فقط `attempt_count`، `last_error` و `next_attempt_at` برای تلاش مجدد به‌روز می‌شوند. در فراخوانی S2 نیز در صورت بروز `UPSTREAM_TIMEOUT`، ستون `ledger_status` روی `UNKNOWN` ذخیره می‌شود و هیچ عملیات جبرانی یا معکوس‌سازی انجام نمی‌شود (`FaultInjectionIntegrationTest` این رفتار را بررسی می‌کند).
- **چگونگی تعیین تکلیف بعدی:** در Webhook، رله‌ی `WebhookOutboxRelay` ارسال را با همان سرآیند ثابت `X-LabBank-Event-Id` تا دریافت `2xx` تکرار می‌کند و S3 با همین شناسه تکرارها را ایمن نادیده می‌گیرد. در S2 نیز فراخوانی مجدد `syncLedgerEntry` با همان `Idempotency-Key` (`stl-ledger-<id>`) یا تطبیق دوره‌ای S6 تکلیف نهایی سند را بدون ثبت تکراری روشن می‌کند.

## ۶. M8 (فقط S3 و S5)

| اجرا | تنظیم شبیه‌ساز | وضعیت نهایی انتقال | Hold (یک بار Capture یا Release؟) | مانده‌ی حساب مبدأ درست است؟ |
|---|---|---|---|---|
| ۱. عادی | `{"delay_ms":100,"duplicate_webhooks":false,"out_of_order":false}` | تراکنش معتبر `...0001`: `SETTLED` (در S3: `COMPLETED`)؛ تراکنش `...0000` (طبق `STL-BR-01`): `FAILED` (`DESTINATION_BANK_REJECTED`) | تراکنش اول `CAPTURED_ONCE` (`1,000,000`) و تراکنش دوم `RELEASED_ONCE` (`500,000`) | بله؛ از `10,000,000` به `9,000,000` ریال (`held=0`) |
| ۲. تأخیر ۱۰ ثانیه | `{"delay_ms":10000,"duplicate_webhooks":false,"out_of_order":false}` | `POST` در `28 ms` با `202 ACCEPTED` برگشت؛ در `+2s` در `PROCESSING` ماند؛ در `+12s` به `SETTLED` (`COMPLETED`) رسید | یک بار `CAPTURED_ONCE` (`2,000,000`) پس از رسیدن Webhook | بله؛ از `9,000,000` به `7,000,000` ریال (`held=0`) |
| ۳. Webhook تکراری و خارج از ترتیب | `{"delay_ms":100,"duplicate_webhooks":true,"out_of_order":true}` | `SETTLED` (در S3: `COMPLETED`)؛ دو بار `ClearingSettled` با `event_id` یکسان + `ClearingProcessing` خارج از ترتیب دریافت و تکراری/قدیمی رد شد | دقیقاً یک بار `CAPTURED_ONCE` (`1,500,000`، `events_applied=1`) | بله؛ از `7,000,000` به `5,500,000` ریال (`held=0`) |
