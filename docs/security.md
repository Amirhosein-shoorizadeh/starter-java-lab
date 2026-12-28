# امنیت سرویس تسویه (S5)

## ۱. خروجی gitleaks

| زمان | تعداد یافته | توضیح |
|---|---|---|
| پیش از این تمرین | 0 | gitleaks 8.21.2 روی کل تاریخچه |
| بعد از این تمرین | 0 | دوباره در Job `secrets` بررسی می‌شود |

## ۲. Secretهای عوض‌شده

Secret واقعی در تاریخچه پیدا نشد. رمز پیش‌فرض توسعه در `application.properties` حذف شد (gitleaks آن را گزارش نکرده بود). رمز Staging از `SETTLEMENT_DB_PASSWORD` می‌آید؛ رمز `ci.yml` فقط برای پایگاه‌داده‌ی موقت CI است.

## ۳. اسکن وابستگی

| بسته | نسخه‌ی قبلی | نسخه‌ی تازه | شناسه‌ها |
|---|---|---|---|
| vite | 8.3.x | طبق `package-lock.json` | GHSA-p4f5-76q4-ffq7 |
| ws | 8.x | طبق `package-lock.json` | GHSA-37g9-w4hg-h9qr |
| jest، babel-jest، ts-jest، jest-environment-jsdom | 29/30 | حذف شد (بی‌استفاده؛ تست‌ها با Vitest) | GHSA-wp8c-jm64-5g84 و زنجیره‌ی glob |
| spring-boot-starter-parent | 3.3.5 | 3.5.16 | اولین اسکن CI: 26 مورد High یا Critical؛ پس از رفع، هیچ موردِ نادیده‌نگرفته (بخش ۷) |

فرانت‌اند: `npm audit` پیش از تغییر 2 بحرانی و 5 بالا، پس از تغییر 0 (۲۶ دسامبر ۲۰۲۶).

## ۴. موارد نادیده‌گرفته

| شناسه یا اثر انگشت | دلیل | تا کی |
|---|---|---|
| `bbe4cd6:WebhookSignatureTest.java:generic-api-key:66` | بردار عمومی آزمون Webhook | دائمی |

## ۵. کلیدهای مشترک

| نام در `.env.example` مخزن `labbank-platform` | صداکننده | مقصد | مقصد چه نگه می‌دارد |
|---|---|---|---|
| `S3_TO_S5_CLEARING_KEY` | S3 | S5 | هش |
| `OPERATOR_TO_S5_REPORT_KEY` | اپراتور | S5 | هش |
| `S5_TO_S3_WEBHOOK_SECRET` | S5 | S3 | کلید (برای HMAC لازم است) |

## ۶. لاگ و سرآیندها

- دستور بررسی لاگ: `docker compose logs service | grep -iE "password|bearer|eyJ"` ؛ نتیجه: بدون مقدار حساس (جز تنظیمات خالی Kafka)
- خروجی `curl -sI http://localhost:3001/ | grep -iE "content-security|x-content-type|referrer-policy"`: هر سه سرآیند هست (خروجی در پایین)
- CORS: خاموش، چون فرانت‌اند از Reverse Proxy استفاده می‌کند.

## ۷. به‌روزرسانی و موارد نادیده‌گرفته‌ی Java (۲۷ دسامبر ۲۰۲۶)

به‌روز شد: Tomcat 10.1.62، Jackson 2.21.7، PostgreSQL JDBC 42.7.12، commons-lang3 3.18.0، snappy-java 1.1.10.9، lz4-java 1.11.4، commons-compress 1.27.1.

نادیده گرفته شد (شناسه و دلیل هر کدام در `osv-scanner.toml`، تا ۳۱ ژانویه ۲۰۲۷): Spring Boot و Spring Framework (رفع آن مهاجرت به Boot 4 می‌خواهد)، kafka-clients (رفع فقط در 4.2.2) و log4j-api.

### خروجی سرآیندهای فرانت‌اند

```
Content-Security-Policy: default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; connect-src 'self'; object-src 'none'; base-uri 'self'; form-action 'self'; frame-ancestors 'none'
X-Content-Type-Options: nosniff
Referrer-Policy: no-referrer
```
