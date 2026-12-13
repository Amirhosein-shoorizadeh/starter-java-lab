package edu.softwarelab.starter.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * بازیابی دستورات تسویه گیرکرده در وضعیت PROCESSING یا ACCEPTED پس از کرش/راه‌اندازی مجدد S5 (STL-NFR-03).
 */
@Component
public class SettlementRecoveryScheduler {

    private static final Logger log = LoggerFactory.getLogger(SettlementRecoveryScheduler.class);

    private final SettlementStateService stateService;
    private final ClearingSettlementProcessor clearingProcessor;
    private final JdbcTemplate jdbcTemplate;
    private final long stuckTimeoutSeconds;
    private final boolean recoveryEnabled;

    public SettlementRecoveryScheduler(
            SettlementStateService stateService,
            ClearingSettlementProcessor clearingProcessor,
            JdbcTemplate jdbcTemplate,
            @Value("${settlement.rtgs.stuck-timeout-seconds:60}") long stuckTimeoutSeconds,
            @Value("${settlement.recovery.enabled:true}") boolean recoveryEnabled) {
        this.stateService = stateService;
        this.clearingProcessor = clearingProcessor;
        this.jdbcTemplate = jdbcTemplate;
        this.stuckTimeoutSeconds = stuckTimeoutSeconds;
        this.recoveryEnabled = recoveryEnabled;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void recoverOnStartup() {
        if (!recoveryEnabled) {
            return;
        }
        recoverStuckImmediateAndReprocess();
    }

    public int recoverStuckImmediateAndReprocess() {
        int released = stateService.recoverStuck(Duration.ofSeconds(-1));
        if (released > 0) {
            log.warn("Recovered {} in-flight PROCESSING transfers on startup", released);
        }
        return reprocessPendingClearingInstructions();
    }

    @Scheduled(fixedDelayString = "${settlement.recovery.interval-ms:5000}")
    public void periodicRecovery() {
        if (!recoveryEnabled) {
            return;
        }
        int released = stateService.recoverStuck(Duration.ofSeconds(stuckTimeoutSeconds));
        if (released > 0) {
            log.warn("Recovered {} stuck PROCESSING transfers after {}s timeout", released, stuckTimeoutSeconds);
        }
        reprocessPendingClearingInstructions();
    }

    public int reprocessPendingClearingInstructions() {
        List<UUID> pendingIds = jdbcTemplate.query(
                """
                SELECT id FROM settlement_transfers
                WHERE external_reference IS NOT NULL
                  AND status IN ('ACCEPTED', 'PENDING')
                ORDER BY created_at ASC
                LIMIT 20
                """,
                (rs, rowNum) -> UUID.fromString(rs.getString("id")));
        for (UUID id : pendingIds) {
            clearingProcessor.processInstruction(id);
        }
        return pendingIds.size();
    }
}
