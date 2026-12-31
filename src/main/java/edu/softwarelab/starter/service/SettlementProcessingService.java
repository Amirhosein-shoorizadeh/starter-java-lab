package edu.softwarelab.starter.service;

import edu.softwarelab.starter.engine.SettlementDecision;
import edu.softwarelab.starter.engine.SettlementEngine;
import edu.softwarelab.starter.entity.SettlementStatus;
import edu.softwarelab.starter.entity.SettlementTransfer;
import edu.softwarelab.starter.repository.SettlementTransferRepository;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * هماهنگ‌کننده‌ی پردازش تراکنش‌ها: claim → موتور (بیرون از تراکنش DB) → ثبت نتیجه.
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
    private final int maxAttempts;
    private final long stuckTimeoutSeconds;
    private final ExecutorService batchExecutor;

    public SettlementProcessingService(
            SettlementTransferRepository repository,
            SettlementStateService state,
            List<SettlementEngine> engines,
            @Value("${settlement.rtgs.max-attempts:3}") int maxAttempts,
            @Value("${settlement.rtgs.stuck-timeout-seconds:60}") long stuckTimeoutSeconds,
            @Value("${settlement.worker.threads:16}") int workerThreads) {
        this.repository = repository;
        this.state = state;
        this.engines = engines;
        this.maxAttempts = maxAttempts;
        this.stuckTimeoutSeconds = stuckTimeoutSeconds;
        int threads = Math.max(1, workerThreads);
        this.batchExecutor = Executors.newFixedThreadPool(threads);
    }

    @PreDestroy
    void shutdown() {
        batchExecutor.shutdown();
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
        SettlementEngine engine = findEngine(transfer.getSettlementType());
        if (engine == null) {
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
        return processClaimed(transfer, findEngine(transfer.getSettlementType()));
    }

    private SettlementEngine findEngine(String settlementType) {
        return engines.stream()
                .filter(e -> e.supports(settlementType))
                .findFirst()
                .orElse(null);
    }

    private ProcessingOutcome processClaimed(SettlementTransfer transfer, SettlementEngine engine) {
        UUID transferId = transfer.getId();
        int attempt = transfer.getAttemptCount();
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

    /** Each worker claims rows in PostgreSQL; competing workers skip those row locks and execute in parallel. */
    public int processPendingBatch(int limit) {
        List<SettlementStateService.Claim> claimed = state.claimPendingBatch(limit);
        if (claimed.isEmpty()) {
            return 0;
        }
        if (claimed.size() == 1) {
            processClaimed(claimed.get(0));
            return 1;
        }
        CompletableFuture<?>[] tasks = claimed.stream()
                .map(claim -> CompletableFuture.runAsync(() -> processClaimed(claim), batchExecutor))
                .toArray(CompletableFuture[]::new);
        CompletableFuture.allOf(tasks).join();
        return claimed.size();
    }

    /** PROCESSINGهای قدیمی‌تر از timeout را آزاد می‌کند. */
    public int recoverStuck() {
        return state.recoverStuck(Duration.ofSeconds(stuckTimeoutSeconds));
    }

    /** PENDING/ACCEPTEDهای باقی‌مانده را پردازش می‌کند. */
    public int retryPending(int limit) {
        return processPendingBatch(limit);
    }
}
