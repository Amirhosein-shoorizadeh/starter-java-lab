package edu.softwarelab.starter.scheduler;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.OffsetDateTime;

/**
 * پاک‌سازی دوره‌ای ردیف‌های قدیمی و تحویل‌شده‌ی outbox برای جلوگیری از رشد بی‌نهایت جدول.
 */
@Component
public class SettlementOutboxCleanupScheduler {

    private static final Logger log = LoggerFactory.getLogger(SettlementOutboxCleanupScheduler.class);
    private static final int BATCH_LIMIT = 1000;

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final int retentionDays;
    private final boolean webhookEnabled;

    public SettlementOutboxCleanupScheduler(
            JdbcTemplate jdbc,
            Clock clock,
            @Value("${settlement.outbox.retention-days:7}") int retentionDays,
            @Value("${settlement.webhook.url:}") String webhookUrl,
            @Value("${settlement.webhook.secret:}") String webhookSecret) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.retentionDays = retentionDays;
        this.webhookEnabled = webhookUrl != null && !webhookUrl.isBlank()
                && webhookSecret != null && !webhookSecret.isBlank();
    }

    @Scheduled(fixedDelayString = "${settlement.outbox.cleanup-ms:3600000}")
    public void cleanup() {
        int deleted = cleanupExpiredOutbox();
        if (deleted > 0) {
            log.info("Cleaned up {} expired outbox rows (retentionDays={})", deleted, retentionDays);
        }
    }

    public int cleanupExpiredOutbox() {
        if (retentionDays <= 0) {
            return 0;
        }
        OffsetDateTime cutoff = OffsetDateTime.now(clock).minusDays(retentionDays);
        if (webhookEnabled) {
            return jdbc.update("""
                    DELETE FROM settlement_result_outbox
                     WHERE id IN (
                         SELECT id FROM settlement_result_outbox
                          WHERE status = 'DELIVERED'
                            AND delivered_at < ?
                            AND webhook_status IN ('DELIVERED', 'SKIPPED', 'FAILED')
                          LIMIT ?
                     )
                    """, cutoff, BATCH_LIMIT);
        }
        return jdbc.update("""
                DELETE FROM settlement_result_outbox
                 WHERE id IN (
                     SELECT id FROM settlement_result_outbox
                      WHERE status = 'DELIVERED'
                        AND delivered_at < ?
                      LIMIT ?
                 )
                """, cutoff, BATCH_LIMIT);
    }
}
