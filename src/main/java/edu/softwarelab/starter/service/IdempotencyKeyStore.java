package edu.softwarelab.starter.service;

import edu.softwarelab.starter.exception.IdempotencyConflictException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * ذخیره‌سازی و بررسی کلیدهای Idempotency-Key در جدول idempotency_keys مطابق الگوی SQL جلسه ۹.
 * عملیات ثبت اولیه با INSERT ... ON CONFLICT DO NOTHING درون همان تراکنش تغییر تجاری انجام می‌شود.
 */
@Service
public class IdempotencyKeyStore {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyKeyStore.class);
    private static final int MIN_RETENTION_HOURS = 24;

    public record ClaimOutcome(boolean claimed, Integer statusCode, String responseBodyJson) {}

    private record StoredEntry(String requestHash, Integer statusCode, String responseBodyJson) {}

    private final JdbcTemplate jdbcTemplate;
    private final int retentionHours;

    public IdempotencyKeyStore(
            JdbcTemplate jdbcTemplate,
            @Value("${settlement.idempotency.ttl-hours:24}") int retentionHours) {
        this.jdbcTemplate = jdbcTemplate;
        this.retentionHours = Math.max(MIN_RETENTION_HOURS, retentionHours);
    }

    /**
     * باید داخل همان تراکنش عملیات تجاری صدا زده شود تا در صورت رقابت هم‌زمان،
     * قفل ردیف PostgreSQL جلوی اثر دوم را بگیرد.
     */
    public ClaimOutcome tryClaim(
            String key,
            String operation,
            String requestHash,
            UUID transactionId,
            String correlationId) {

        int inserted = jdbcTemplate.update(
                """
                INSERT INTO idempotency_keys(key, operation, request_hash)
                VALUES (?, ?, ?)
                ON CONFLICT (key, operation) DO NOTHING
                """,
                key, operation, requestHash);

        if (inserted == 1) {
            return new ClaimOutcome(true, null, null);
        }

        List<StoredEntry> rows = jdbcTemplate.query(
                """
                SELECT request_hash, status_code, response_body::text AS response_body_text
                FROM idempotency_keys
                WHERE key = ? AND operation = ?
                """,
                (rs, rowNum) -> new StoredEntry(
                        rs.getString("request_hash"),
                        rs.getObject("status_code", Integer.class),
                        rs.getString("response_body_text")),
                key, operation);

        if (rows.isEmpty()) {
            throw IdempotencyConflictException.inProgress(
                    key, transactionId, correlationId,
                    "Concurrent idempotency state changed; please retry");
        }

        StoredEntry existing = rows.get(0);
        if (!Objects.equals(existing.requestHash(), requestHash)) {
            log.warn("Idempotency-Key reused with different payload: key={}, operation={}, correlation_id={}",
                    key, operation, correlationId);
            throw IdempotencyConflictException.keyReused(
                    key,
                    transactionId,
                    correlationId,
                    "Idempotency-Key '" + key + "' was already used with a different request body");
        }

        if (existing.statusCode() == null) {
            throw IdempotencyConflictException.inProgress(
                    key,
                    transactionId,
                    correlationId,
                    "A request with the same Idempotency-Key is currently in progress");
        }

        log.info("Replaying stored response for Idempotency-Key={}, operation={}, status={}, correlation_id={}",
                key, operation, existing.statusCode(), correlationId);
        return new ClaimOutcome(false, existing.statusCode(), existing.responseBodyJson());
    }

    public void complete(String key, String operation, int statusCode, String responseBodyJson) {
        jdbcTemplate.update(
                """
                UPDATE idempotency_keys
                SET status_code = ?, response_body = CAST(? AS jsonb)
                WHERE key = ? AND operation = ?
                """,
                statusCode, responseBodyJson, key, operation);
    }

    /** پاک‌سازی دوره‌ای کلیدهای قدیمی‌تر از حداقل ۲۴ ساعت. */
    @Scheduled(fixedDelayString = "${settlement.idempotency.cleanup-interval-ms:3600000}")
    public int purgeExpiredKeys() {
        int deleted = jdbcTemplate.update(
                "DELETE FROM idempotency_keys WHERE created_at < now() - make_interval(hours => ?)",
                retentionHours);
        if (deleted > 0) {
            log.info("Purged {} expired idempotency_keys older than {} hours", deleted, retentionHours);
        }
        return deleted;
    }

    public int getRetentionHours() {
        return retentionHours;
    }
}
