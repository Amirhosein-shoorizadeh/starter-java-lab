# مدل تهدید سرویس تسویه (S5 Settlement Gateway)

## ۱. نمودار جریان داده

```mermaid
flowchart LR
  OP([اپراتور / مرورگر])
  S3([S3 Payment])
  S6([S6 Reconciliation])
  subgraph NET["شبکه‌ی Compose (بودن در شبکه هویت نیست)"]
    FE[nginx فرانت‌اند]
    S5[سرویس S5]
    DB[(PostgreSQL)]
    K[(Kafka)]
  end
  OP -- "1: HTTP + کلید اپراتور" --> FE
  FE -- "2: proxy" --> S5
  S3 -- "3: HTTP + کلید S3" --> S5
  S3 -- "4: دستور انتقال" --> K
  K -- "4" --> S5
  S5 -- "5: SQL" --> DB
  S5 -- "6: Webhook امضاشده" --> S3
  S5 -- "7: نتیجه و گزارش" --> K
  K --> S6
```

## ۲. داده‌های حساس

| داده | کجا | چرا حساس است | چه کسی حق دارد |
|---|---|---|---|
| دستور تسویه (شبا، مبلغ، وضعیت) | PostgreSQL، Kafka، API | جابه‌جایی پول | S3 ثبت و پیگیری |
| گزارش روزانه | API، Kafka | همه‌ی تراکنش‌های روز | اپراتور، S6 |
| کلیدهای سرویس و Webhook | متغیر محیطی | جعل هویت S3 یا S5 | فقط دو طرف |

## ۳. جدول STRIDE

مسیر کلاس‌ها نسبت به `src/main/java/edu/softwarelab/starter/` است.

| # | جریان | دسته | تهدید | راهکار | محل در کد | آزمون |
|---|---|---|---|---|---|---|
| 1 | 3 | Spoofing | هر Container دستور تسویه یا پردازش RTGS بفرستد | کلید سرویس، مقایسه‌ی زمان-ثابت هش | `security/ApiKeyFilter.java` | `noKey_401_nothingStored`، `unknownKey_401_nothingStored` |
| 2 | 1، 3 | Elevation of Privilege | اپراتور دستور ثبت کند یا S3 گزارش کل روز را بخواند | هر کلید فقط مسیرهای خودش (403) | `security/ApiKeyFilter.java` | `operatorKeyCannotCreateInstruction_403`، `reportWithoutKey401_withS3Key403` |
| 3 | 3 | Information Disclosure | خواندن انتقال با دانستن شناسه (BOLA) | فقط کلید S3؛ رد پیش از جست‌وجوی شیء | `security/ApiKeyFilter.java` | `bola_operatorKeyCannotReadTransfer_403_nothingLeaks` |
| 4 | 3 | Tampering | مبلغ منفی، اعشاری، رشته یا بزرگ‌تر از int64؛ شبای غلط | قاعده‌ی «فقط مجاز» | `validation/` | `invalidAmounts_400_nothingStored`، `ibanWithWrongCheckDigits_400_nothingStored` |
| 5 | 3 | Tampering / Repudiation | تکرار `transactionId` در RTGS سابقه‌ی قبلی را بازنویسی کند | فقط INSERT؛ تکراری 409 | `entity/RtgsTransaction.java` | `reusedRtgsTransactionIdCannotOverwriteHistory_409` |
| 6 | 3 | Denial of Service | بدنه‌ی بسیار بزرگ یا صفحه‌ی بسیار بزرگ | سقف 1MB و `limit ≤ 200` | `security/RequestSizeLimitFilter.java`، `controller/SettlementReportController.java` | `oversizedBody_413`، `limitAboveMaximum_400` |
| 7 | 6 | Spoofing / Tampering | `SETTLED` جعلی به Webhook S3 | HMAC روی `t` و بدنه؛ همان `Event-Id` در تلاش دوباره (بررسی سمت S3) | `scheduler/SettlementWebhookPublisher.java`، `webhook/WebhookSignature.java` | `sharedTestVector`، `retryKeepsEventIdAndBodyAndSignsEveryAttempt` |
| 8 | 1 | Information Disclosure | سایت دیگر پاسخ API را بخواند | CORS خاموش (Reverse Proxy) | `controller/HealthController.java` | `corsFromUnknownOriginIsNotAllowed` |

## ۴. تصمیم‌ها

- دسترسی غیرمجاز: **403** در همه‌ی Endpointها. بررسی نقش پیش از جست‌وجوی شیء است، پس وجود یا نبود شیء لو نمی‌رود. S5 مالکیت به تفکیک مشتری ندارد.
- S5 توکن مشتری نمی‌گیرد.
- صداکننده‌ها با `Authorization: Bearer <key>` معرفی می‌شوند: S3 با `S3_TO_S5_CLEARING_KEY` و اپراتور با `OPERATOR_TO_S5_REPORT_KEY`. سرویس فقط هش SHA-256 را نگه می‌دارد.

## ۵. ریسک‌های پذیرفته‌شده

- ترافیک داخل Compose با HTTP ساده است و HSTS معنا ندارد.
- **Kafka احراز هویت ندارد:** هر کسی در شبکه می‌تواند دستور انتقال جعلی منتشر کند (جریان 4). رفع آن تغییر Broker مشترک را می‌خواهد.
- رقم کنترل شبا در مسیر Kafka بررسی نمی‌شود (فقط در HTTP).
- `/orders` (باقی‌مانده‌ی Starter)، `/actuator/prometheus` و Swagger باز هستند.
- محدودیت نرخ درخواست نداریم.
- کلید S3 در فرم فرانت‌اند فقط برای آزمون محلی است و در حافظه می‌ماند.
