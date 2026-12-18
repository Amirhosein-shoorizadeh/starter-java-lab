package edu.softwarelab.starter.service;

import edu.softwarelab.starter.engine.NetworkFaultSimulator;
import edu.softwarelab.starter.engine.NetworkFaultSimulator.Engine;
import edu.softwarelab.starter.engine.SettlementDecision;
import edu.softwarelab.starter.engine.SettlementEngine;
import edu.softwarelab.starter.entity.SettlementStatus;
import edu.softwarelab.starter.entity.SettlementTransfer;
import edu.softwarelab.starter.entity.SettlementType;
import edu.softwarelab.starter.repository.SettlementTransferRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * هماهنگ‌کننده‌ی پردازش یک تراکنش: claim → موتور (بیرون از تراکنش DB) → ثبت نتیجه.
 * عمداً @Transactional نیست تا هنگام تصمیم‌گیری موتور connection دیتابیس نگه داشته نشود.
 * این سرویس هیچ پیامی به Kafka/S3 نمی‌فرستد.
 */
@Service
public class SettlementProcessingService {

    public enum ProcessingOutcome { SETTLED, FAILED, SKIPPED, RETRY_LATER }

    private static final Logger log = LoggerFactory.getLogger(SettlementProcessingService.class);

    private final SettlementTransferRepository repository;
    private final SettlementStateService state;
    private final List<SettlementEngine> engines;
    private final NetworkFaultSimulator faultSimulator;
    private final int maxAttempts;
    private final long stuckTimeoutSeconds;

    public SettlementProcessingService(
            SettlementTransferRepository repository,
            SettlementStateService state,
            List<SettlementEngine> engines,
            NetworkFaultSimulator faultSimulator,
            @Value("${settlement.rtgs.max-attempts:3}") int maxAttempts,
            @Value("${settlement.rtgs.stuck-timeout-seconds:60}") long stuckTimeoutSeconds) {
        this.repository = repository;
        this.state = state;
        this.engines = engines;
        this.faultSimulator = faultSimulator;
        this.maxAttempts = maxAttempts;
        this.stuckTimeoutSeconds = stuckTimeoutSeconds;
    }

    public ProcessingOutcome process(UUID transferId) {
        SettlementTransfer transfer = repository.findById(transferId).orElse(null);
        if (transfer == null) {
            log.warn("Transfer {} not found; nothing to process", transferId);
            return ProcessingOutcome.SKIPPED;
        }
        if (!SettlementStatus.isReadyForProcessing(transfer.getStatus())) {
            log.info("Transfer {} is {}; not reprocessing", transferId, transfer.getStatus());
            return ProcessingOutcome.SKIPPED;
        }
        SettlementEngine engine = engines.stream()
                .filter(e -> e.supports(transfer.getSettlementType()))
                .findFirst()
                .orElse(null);
        if (engine == null && !(SettlementType.isBatchPaya(transfer.getSettlementType())
                && faultSimulator.isEnabled())) {
            log.debug("No engine supports type {} (transfer {})", transfer.getSettlementType(), transferId);
            return ProcessingOutcome.SKIPPED;
        }
        if (!state.claim(transferId, transfer.getAttemptCount())) {
            log.info("Transfer {} was claimed or finalized by someone else", transferId);
            return ProcessingOutcome.SKIPPED;
        }
        transfer.setStatus(SettlementStatus.PROCESSING);
        transfer.setAttemptCount(transfer.getAttemptCount() + 1);
        return processClaimed(transfer, engine);
    }

    /** Called only for rows already claimed by {@link SettlementStateService#claimPendingBatch(int)}. */
    private ProcessingOutcome processClaimed(SettlementStateService.Claim claim) {
        SettlementTransfer transfer = repository.findById(claim.id()).orElse(null);
        if (transfer == null || !SettlementStatus.PROCESSING.equals(transfer.getStatus())
                || transfer.getAttemptCount() != claim.attempt()) {
            return ProcessingOutcome.SKIPPED;
        }
        SettlementEngine engine = engines.stream()
                .filter(e -> e.supports(transfer.getSettlementType()))
                .findFirst()
                .orElse(null);
        return processClaimed(transfer, engine);
    }

    private ProcessingOutcome processClaimed(SettlementTransfer transfer, SettlementEngine engine) {
        UUID transferId = transfer.getId();
        int attempt = transfer.getAttemptCount();
        if (faultSimulator.isEnabled()) {
            Engine policy = SettlementType.isBatchPaya(transfer.getSettlementType()) ? Engine.ACH : Engine.RTGS;
            try {
                if (faultSimulator.beforeExecution(policy).isPresent()) {
                    return releaseForRetry(transferId, attempt);
                }
            } catch (InterruptedException interrupted) {
                try {
                    return releaseForRetry(transferId, attempt);
                } finally {
                    Thread.currentThread().interrupt();
                }
            }
        }
        if (engine == null) {
            state.release(transferId, attempt);
            return ProcessingOutcome.SKIPPED;
        }

        SettlementDecision decision;
        try {
            decision = engine.decide(transfer);
        } catch (RuntimeException ex) {
            // هر خطای غیرمنتظره مثل خطای موقت رفتار می‌کند: نتیجه‌ی نهایی ساخته نمی‌شود.
            if (attempt >= maxAttempts) {
                log.error("Transfer {} failed {} times; marking FAILED", transferId, attempt, ex);
                return state.finalizeTransfer(transferId, attempt, SettlementDecision.failed(
                        "RETRY_EXHAUSTED", "Settlement failed after " + attempt + " attempts"))
                        ? ProcessingOutcome.FAILED : ProcessingOutcome.SKIPPED;
            }
            log.warn("Transient failure for transfer {} (attempt {}): {}", transferId, attempt, ex.getMessage());
            return releaseForRetry(transferId, attempt);
        }

        if (!state.finalizeTransfer(transferId, attempt, decision)) {
            log.warn("Transfer {} was finalized concurrently; result discarded", transferId);
            return ProcessingOutcome.SKIPPED;
        }
        return decision.outcome() == SettlementDecision.Outcome.SETTLED
                ? ProcessingOutcome.SETTLED
                : ProcessingOutcome.FAILED;
    }

    private ProcessingOutcome releaseForRetry(UUID transferId, int attempt) {
        return state.release(transferId, attempt) ? ProcessingOutcome.RETRY_LATER : ProcessingOutcome.SKIPPED;
    }

    /** Each worker claims rows in PostgreSQL; competing workers skip those row locks. */
    public int processPendingBatch(int limit) {
        List<SettlementStateService.Claim> claimed = state.claimPendingBatch(limit);
        for (SettlementStateService.Claim claim : claimed) {
            processClaimed(claim);
        }
        return claimed.size();
    }

    /** برای فراخوانی دستی یا scheduler آینده: PROCESSINGهای گیرکرده را آزاد می‌کند. */
    public int recoverStuck() {
        return state.recoverStuck(Duration.ofSeconds(stuckTimeoutSeconds));
    }

    /** برای فراخوانی دستی یا scheduler آینده: RTGSهای ACCEPTED مانده را دوباره پردازش می‌کند. */
    public int retryPending(int limit) {
        return processPendingBatch(limit);
    }
}
