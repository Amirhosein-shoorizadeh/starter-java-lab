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


```powershell
curl -i http://localhost:8085/health
HTTP/1.1 200
Vary: Origin
Vary: Access-Control-Request-Method
Vary: Access-Control-Request-Headers
Content-Type: application/json
Transfer-Encoding: chunked
Date: Mon, 14 Dec 2026 16:13:03 GMT

{"status":"UP"}
D:\project\starter-java-lab>curl -i http://localhost:8086/health
HTTP/1.1 200
Vary: Origin
Vary: Access-Control-Request-Method
Vary: Access-Control-Request-Headers
Content-Type: application/json
Transfer-Encoding: chunked
Date: Mon, 14 Dec 2026 16:13:10 GMT

{"status":"UP"}
```


### Concurrent submission across two instances

- Total requests: 10
- Instance 1 (port 8085): 5 requests
- Instance 2 (port 8086): 5 requests
- HTTP responses: 10 × 202 Accepted
- Database verification: 1 row for the tested transfer ID

Result: PASS

The concurrent requests sent to two service instances
created exactly one settlement transfer record.

```powershell
POST /api/v1/clearing-instructions  x10  ports=8085,8086  key=unique   (responses in fire-results/20261214-173631/)
per port:
        5 8085 202
        5 8086 202
total:
       10 202
000 means the request did not reach the service (wrong port, service down).
```

```powershell
s5_settlement_db=# SELECT
    id,
    COUNT(*) AS instruction_count
FROM settlement_transfers
WHERE id = 'bef21580-aa8b-42ad-98ed-7e47514db83e'
GROUP BY id;
                  id                  | instruction_count
--------------------------------------+-------------------
 bef21580-aa8b-42ad-98ed-7e47514db83e |                 1
(1 row)

s5_settlement_db=#
```

### Concurrent batch processing and Outbox verification

- Seeded settlement instructions: 100
- Final SETTLED instructions: 95
- Final FAILED instructions: 5
- Total Outbox records: 100
- Unique transfer IDs in Outbox: 100
- DELIVERED Outbox records: 100
- Missing Outbox records for final transfers: 0

Result: PASS for database and Outbox invariants.

All 100 settlement instructions reached a final state.
Each instruction had exactly one unique Outbox record,
and all 100 Outbox records reached DELIVERED status.

Note: Automated concurrent-worker test evidence is
recorded separately.

```powershell
s5_settlement_db=# WITH inserted AS (
    INSERT INTO settlement_transfers (
        id,
        idempotency_key,
        correlation_id,
        destination_iban,
        amount,
        currency,
        settlement_type,
        status
    )
    SELECT
        gen_random_uuid(),
        's10-manual-' || n,
        's10-manual-' || n,
        'IR123456789012345678901234',
        1000,
        'IRR',
        'RTGS',
        'ACCEPTED'
    FROM generate_series(1, 100) AS n
    RETURNING id
)
SELECT COUNT(*) AS inserted_count
FROM inserted;
 inserted_count
----------------
            100
(1 row)

s5_settlement_db=# SELECT
    status,
    COUNT(*) AS total
FROM settlement_transfers
WHERE idempotency_key LIKE 's10-manual-%'
GROUP BY status
ORDER BY status;
 status  | total
---------+-------
 FAILED  |     5
 SETTLED |    95
(2 rows)

s5_settlement_db=# SELECT
    COUNT(*) AS outbox_rows,
    COUNT(DISTINCT transfer_id) AS unique_transfers
FROM settlement_result_outbox
WHERE transfer_id IN (
    SELECT id
    FROM settlement_transfers
    WHERE idempotency_key LIKE 's10-manual-%'
);
 outbox_rows | unique_transfers
-------------+------------------
         100 |              100
(1 row)

s5_settlement_db=# SELECT COUNT(*) AS missing_outbox
FROM settlement_transfers t
LEFT JOIN settlement_result_outbox o
    ON o.transfer_id = t.id
WHERE t.idempotency_key LIKE 's10-manual-%'
  AND t.status IN ('SETTLED', 'FAILED')
  AND o.transfer_id IS NULL;
 missing_outbox
----------------
              0
(1 row)

s5_settlement_db=#
```





## ۳. خطاهایی که دیدیم

| چه دیدیم | SQLSTATE | علت | اقدام |
|---|---|---|---|
| اتصال Maven به PostgreSQL محلی برقرار نشد | `08001` | JDBC نتوانست اتصال برقرار کند | تست PostgreSQL در CI با سرویس جداگانه اجرا می‌شود |
| راه‌اندازی Compose پاسخ نداد | — | علت مشخص نشد | پیکربندی با `docker compose config -q` بررسی شد |
| شمار ارسال‌های Producer آزمایشی در CI کمتر از ۱۰۰ بود | — | منشأ اختلاف تأیید نشد | آزمون جداگانهٔ برداشت دسته، ۱۰۰ نتیجهٔ پایدار Outbox و یک فراخوانی موتور برای هر دستور را بررسی کرد؛ تحویل Kafka تأیید نشده است |

## ۴. Idempotency-Key هم‌زمان

- Endpoint: `POST /api/v1/clearing-instructions`
- Test: `concurrentSameKeyRequestsReplayOneInstruction`
- Concurrent requests: 10
- Idempotency-Key: Identical across all requests
- CI repetitions: 10
- Result: All requests returned HTTP 202 with the same instruction ID.
- Database verification: Exactly one settlement transfer record.

### Duplicate-effect prevention

The duplicate-effect prevention logic is implemented in:

- **File:** `TransferIngestionService.java`
- **Method:** `accept(ExecuteExternalTransfer command)`
- **Repository:** `SettlementTransferRepository.java`
- **Repository lookup:** `findByIdempotencyKey(String idempotencyKey)`
- **Database protection:** Unique constraint on `idempotency_key`.

The service checks whether the transaction ID or idempotency key already exists before attempting insertion. The database unique constraint provides the final protection against duplicate records under concurrent requests.

The new record is inserted using `repository.save(transfer)` only after the initial duplicate check.

**Result: PASS**

Ten concurrent requests using the same Idempotency-Key produced one settlement transfer record and returned the same instruction ID.

## ۵. فرانت‌اند


| آزمون | فرم | نتیجه                                                                | اثر در پایگاه‌داده   |
|---|---|----------------------------------------------------------------------|----------------------|
| دوبار کلیک سریع | ثبت دستور | فقط یک رکورد در دیتابیس ذخیره شد | فقط یکبار ثبت شد|
| دو تب مرورگر | ثبت دستور با شناسه یکسان و مبلغ متفاوت | آزمون خودکار نمایش تعارض و بازخوانی وضعیت موفق؛ اجرای دستی تأیید نشد | فقط یکبار ثبت شد|
| پیام ۴۰۹ | ثبت دستور | «این شناسهٔ دستور قبلاً با اطلاعات متفاوت ثبت شده است.»              |  فقط یکبار ثبت شد |


### Test 1: Rapid double-click

- Form: Settlement instruction submission
- Idempotency key: Generated when the form opens
- Submit button: Disabled while the request is in flight
- Database verification: One settlement transfer record

Result: PASS 

```powershell
s5_settlement_db=# SELECT id, idempotency_key, status
FROM settlement_transfers
WHERE id = 'ea47af1f-c2e9-4b80-a450-229b1f6291ec';
                  id                  |           idempotency_key            | status
--------------------------------------+--------------------------------------+---------
 ea47af1f-c2e9-4b80-a450-229b1f6291ec | ab835db3-4476-4cac-88a8-2f155df70d20 | SETTLED
(1 row)
```

### Test 2: Two browser tabs

- Two tabs opened independently
- Same transfer_id submitted from both tabs
- Different Idempotency-Key values
- First request: 202 Accepted
- Second request: 409 Conflict
- Conflict detail displayed to the user
- Database verification: One settlement transfer record

Result: PASS 
```powershell
s5_settlement_db=# SELECT id, COUNT(*) AS total
FROM settlement_transfers
WHERE id = 'b81de0a7-6d25-4624-a9a6-25b0fc970811'
GROUP BY id;
                  id                  | total
--------------------------------------+-------
 b81de0a7-6d25-4624-a9a6-25b0fc970811 |     1
(1 row)
```
