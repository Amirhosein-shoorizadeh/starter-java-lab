-- Session 11 (S5 CI): 10,000 settlement transfers over 20 days (500 per day)
-- Smaller dataset for GitHub Actions perf-smoke guard.

SELECT setseed(0.42);

TRUNCATE TABLE settlement_transfers CASCADE;

INSERT INTO settlement_transfers (
    id,
    idempotency_key,
    correlation_id,
    source_iban,
    destination_iban,
    amount,
    currency,
    settlement_type,
    status,
    failure_reason,
    created_at,
    settled_at,
    attempt_count
)
SELECT
    gen_random_uuid(),
    'seed-ci-' || g::text,
    'corr-ci-' || g::text,
    'IR' || lpad((g % 100)::text, 2, '0') || '099000000000000' || lpad((g % 10000)::text, 7, '0'),
    'IR' || lpad(((g + 1) % 100)::text, 2, '0') || '099000000000000' || lpad(((g + 1) % 10000)::text, 7, '0'),
    (random() * 900000)::bigint * 1000 + 1000,
    'IRR',
    CASE WHEN g % 3 = 0 THEN 'RTGS' WHEN g % 3 = 1 THEN 'SATNA' ELSE 'PAYA' END,
    CASE WHEN random() < 0.97 THEN 'SETTLED' ELSE 'FAILED' END,
    NULL,
    ts,
    ts + interval '2 minutes',
    1
FROM generate_series(0, 9999) g,
     LATERAL (
         SELECT timestamptz '2026-11-12 00:00+03:30'
                + (g / 500) * interval '1 day'
                + random() * interval '23 hours' AS ts
     ) t;

ANALYZE settlement_transfers;
