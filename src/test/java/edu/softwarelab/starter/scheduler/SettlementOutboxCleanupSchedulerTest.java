package edu.softwarelab.starter.scheduler;

import edu.softwarelab.starter.PostgresIntegrationTest;
import edu.softwarelab.starter.engine.SettlementDecision;
import edu.softwarelab.starter.entity.SettlementTransfer;
import edu.softwarelab.starter.repository.SettlementTransferRepository;
import edu.softwarelab.starter.service.SettlementStateService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class SettlementOutboxCleanupSchedulerTest extends PostgresIntegrationTest {

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private SettlementTransferRepository transferRepository;

    @Autowired
    private SettlementStateService stateService;

    private final Clock fixedClock = Clock.fixed(Instant.parse("2026-10-20T12:00:00Z"), ZoneOffset.UTC);

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM settlement_result_outbox");
        transferRepository.deleteAll();
    }

    private UUID createOutboxRow(String status, OffsetDateTime deliveredAt, String webhookStatus) {
        UUID id = UUID.randomUUID();
        SettlementTransfer t = new SettlementTransfer();
        t.setId(id);
        t.setIdempotencyKey("cleanup-" + id);
        t.setCorrelationId("corr-" + id);
        t.setDestinationIban("IR430120000000000000000001");
        t.setAmount(10_000L);
        t.setSettlementType("RTGS");
        t.setStatus("ACCEPTED");
        transferRepository.save(t);
        assertThat(stateService.claim(id, 0)).isTrue();
        assertThat(stateService.finalizeTransfer(id, 1, SettlementDecision.settled())).isTrue();

        jdbc.update("""
                UPDATE settlement_result_outbox
                   SET status = ?, delivered_at = ?, webhook_status = ?
                 WHERE transfer_id = ?
                """, status, deliveredAt, webhookStatus, id);
        return id;
    }

    @Test
    void deletesOnlyExpiredDeliveredOutboxRows() {
        OffsetDateTime tenDaysAgo = OffsetDateTime.now(fixedClock).minusDays(10);
        OffsetDateTime twoDaysAgo = OffsetDateTime.now(fixedClock).minusDays(2);

        UUID expiredKafkaOnly = createOutboxRow("DELIVERED", tenDaysAgo, "PENDING");
        UUID expiredBoth = createOutboxRow("DELIVERED", tenDaysAgo, "DELIVERED");
        UUID recentDelivered = createOutboxRow("DELIVERED", twoDaysAgo, "DELIVERED");
        UUID stillPending = createOutboxRow("PENDING", null, "PENDING");

        // وقتی webhook فعال است، ردیف با webhook_status=PENDING حفظ می‌شود
        SettlementOutboxCleanupScheduler withWebhook = new SettlementOutboxCleanupScheduler(
                jdbc, fixedClock, 7, "https://s3.example/webhook", "secret");
        assertThat(withWebhook.cleanupExpiredOutbox()).isEqualTo(1);
        assertThat(existsOutbox(expiredBoth)).isFalse();
        assertThat(existsOutbox(expiredKafkaOnly)).isTrue();
        assertThat(existsOutbox(recentDelivered)).isTrue();
        assertThat(existsOutbox(stillPending)).isTrue();

        // وقتی webhook غیرفعال است، ردیف منقضی‌شده‌ی DELIVERED هم پاک می‌شود
        SettlementOutboxCleanupScheduler withoutWebhook = new SettlementOutboxCleanupScheduler(
                jdbc, fixedClock, 7, "", "");
        assertThat(withoutWebhook.cleanupExpiredOutbox()).isEqualTo(1);
        assertThat(existsOutbox(expiredKafkaOnly)).isFalse();
        assertThat(existsOutbox(recentDelivered)).isTrue();
        assertThat(existsOutbox(stillPending)).isTrue();
    }

    private boolean existsOutbox(UUID transferId) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM settlement_result_outbox WHERE transfer_id = ?",
                Integer.class, transferId);
        return count != null && count > 0;
    }
}
