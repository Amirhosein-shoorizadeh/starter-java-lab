# گزارش جلسه ۱۲ — سرویس تسویه (S5)

## ۱. پنج تهدید اصلی

| تهدید | STRIDE | راهکار | آزمون حمله |
|---|---|---|---|
| درخواست تسویه از Container ناشناس | Spoofing | کلید سرویس | `noKey_401_nothingStored` |
| استفاده از کلید در مسیر غیرمجاز | Elevation of Privilege | Policy برای هر کلید | `operatorKeyCannotCreateInstruction_403` |
| مبلغ یا شبای نامعتبر | Tampering | اعتبارسنجی سخت‌گیرانه | `invalidAmounts_400_nothingStored` |
| بازنویسی تراکنش RTGS | Tampering | فقط INSERT | `reusedRtgsTransactionIdCannotOverwriteHistory_409` |
| Webhook جعلی به S3 | Spoofing | HMAC و `Event-Id` ثابت | `sharedTestVector`، `retryKeepsEventIdAndBodyAndSignsEveryAttempt` |

## ۲. آزمون‌های حمله

`SecurityAttackTest` (۱۲ آزمون)، `WebhookSignatureTest`، `SettlementWebhookDeliveryTest`.
لینک اجرای سبز CI: https://github.com/Amirhosein-shoorizadeh/starter-java-lab/pull/41/checks

## ۳. gitleaks و اسکن وابستگی

| | پیش | پس |
|---|---|---|
| یافته‌های gitleaks | 0 | 0 |
| بالا یا بحرانی در وابستگی سرویس | 26 (اولین اسکن CI، پس از Boot 3.5.16) | 0 نادیده‌نگرفته؛ 8 شناسه با دلیل نادیده گرفته شد |
| بالا یا بحرانی در فرانت‌اند | 7 | 0 |

Secret واقعی پیدا نشد. Spring Boot و vite به‌روز شدند و Jest بی‌استفاده حذف شد.

## ۴. دو تصمیم

- دسترسی غیرمجاز: 403، پیش از جست‌وجوی شیء.
- S5 توکن مشتری نمی‌گیرد؛ S3 و اپراتور هر کدام کلید جدا دارند و فقط هش آن نگه داشته می‌شود.

## ۵. ریسک‌های پذیرفته‌شده

HTTP داخل Compose؛ Kafka بدون احراز هویت؛ بررسی نکردن رقم کنترل شبا در مسیر Kafka؛ باز بودن `/orders`، metrics و Swagger؛ نبود محدودیت نرخ.
