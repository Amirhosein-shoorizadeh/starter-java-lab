package edu.softwarelab.starter.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * تراکنش‌های کوتاه مدیریت قفل و ثبت نتیجه در جدول outbox برای Relay.
 */
@Service
public class OutboxLeaseTxService {

    public record OutboxRow(
            long id,
            UUID eventId,
            String routingKey,
            String payloadJson,
            String correlationId,
            int attemptCount
    ) {}

    private final JdbcTemplate jdbcTemplate;

    public OutboxLeaseTxService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public List<OutboxRow> claimDueRows(int limit, int leaseSeconds) {
        List<OutboxRow> rows = jdbcTemplate.query(
                """
                SELECT id, event_id, routing_key, payload::text AS payload_json, correlation_id, attempt_count
                FROM outbox
                WHERE published_at IS NULL AND next_attempt_at <= now()
                ORDER BY id
                LIMIT ?
                FOR UPDATE SKIP LOCKED
                """,
                (rs, rowNum) -> new OutboxRow(
                        rs.getLong("id"),
                        UUID.fromString(rs.getString("event_id")),
                        rs.getString("routing_key"),
                        rs.getString("payload_json"),
                        rs.getString("correlation_id"),
                        rs.getInt("attempt_count")),
                limit);

        for (OutboxRow row : rows) {
            jdbcTemplate.update(
                    "UPDATE outbox SET next_attempt_at = now() + make_interval(secs => ?) WHERE id = ?",
                    leaseSeconds, row.id());
        }
        return rows;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markPublished(long outboxId, int attemptsUsed) {
        jdbcTemplate.update(
                """
                UPDATE outbox
                SET published_at = now(),
                    attempt_count = attempt_count + ?,
                    last_error = NULL
                WHERE id = ?
                """,
                attemptsUsed, outboxId);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markFailedAttempt(long outboxId, int attemptsUsed, int backoffSeconds, String errorMessage) {
        String truncated = errorMessage != null && errorMessage.length() > 500
                ? errorMessage.substring(0, 500)
                : errorMessage;
        jdbcTemplate.update(
                """
                UPDATE outbox
                SET attempt_count = attempt_count + ?,
                    next_attempt_at = now() + make_interval(secs => ?),
                    last_error = ?
                WHERE id = ?
                """,
                attemptsUsed, backoffSeconds, truncated, outboxId);
    }
}
