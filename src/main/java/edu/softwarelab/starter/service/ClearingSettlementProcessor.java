package edu.softwarelab.starter.service;

import edu.softwarelab.starter.dto.SimulatorConfigDto;
import edu.softwarelab.starter.engine.SettlementDecision;
import edu.softwarelab.starter.entity.SettlementStatus;
import edu.softwarelab.starter.entity.SettlementTransfer;
import edu.softwarelab.starter.repository.SettlementTransferRepository;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.random.RandomGenerator;
import java.util.regex.Pattern;

/**
 * پردازشگر ناهمگام دستورات تسویه بیرونی با اعمال قاعده‌ی STL-BR-01 (رد شبای مختوم به 0000)،
 * تنظیمات شبیه‌ساز STL-FR-08/09 و ثبت اتمیک نتیجه‌ی تسویه + Outbox Webhook.
 */
@Service
public class ClearingSettlementProcessor {

    private static final Logger log = LoggerFactory.getLogger(ClearingSettlementProcessor.class);
    private static final Pattern IR_IBAN = Pattern.compile("^IR\\d{24}$");

    private final SettlementTransferRepository transferRepository;
    private final SettlementStateService stateService;
    private final SettlementFinalizationTxService finalizationTxService;
    private final SimulatorConfigService simulatorConfigService;
    private final RandomGenerator random;
    private final long maxAmount;
    private final int maxAttempts;
    private final ExecutorService executor;

    @Autowired
    public ClearingSettlementProcessor(
            SettlementTransferRepository transferRepository,
            SettlementStateService stateService,
            SettlementFinalizationTxService finalizationTxService,
            SimulatorConfigService simulatorConfigService,
            RandomGenerator random,
            @Value("${settlement.rtgs.max-amount:100000000000}") long maxAmount,
            @Value("${settlement.rtgs.max-attempts:3}") int maxAttempts) {
        this.transferRepository = transferRepository;
        this.stateService = stateService;
        this.finalizationTxService = finalizationTxService;
        this.simulatorConfigService = simulatorConfigService;
        this.random = random;
        this.maxAmount = maxAmount;
        this.maxAttempts = maxAttempts;
        this.executor = Executors.newFixedThreadPool(4);
    }

    public void processAsync(UUID transferId) {
        executor.submit(() -> {
            try {
                processInstruction(transferId);
            } catch (Exception ex) {
                log.error("Async clearing execution failed for transfer {}", transferId, ex);
            }
        });
    }

    public SettlementProcessingService.ProcessingOutcome processInstruction(UUID transferId) {
        SettlementTransfer transfer = transferRepository.findById(transferId).orElse(null);
        if (transfer == null) {
            return SettlementProcessingService.ProcessingOutcome.SKIPPED;
        }
        if (!SettlementStatus.isReadyForProcessing(transfer.getStatus())) {
            return SettlementProcessingService.ProcessingOutcome.SKIPPED;
        }
        if (!stateService.claim(transferId)) {
            return SettlementProcessingService.ProcessingOutcome.SKIPPED;
        }

        int attempt = transfer.getAttemptCount() + 1;
        SimulatorConfigDto config = simulatorConfigService.getConfig();

        if (config.delayMs() != null && config.delayMs() > 0) {
            try {
                Thread.sleep(config.delayMs());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                stateService.release(transferId);
                return SettlementProcessingService.ProcessingOutcome.RETRY_LATER;
            }
        }

        SettlementDecision decision;
        try {
            decision = evaluateTransfer(transfer, config);
        } catch (RuntimeException ex) {
            if (attempt >= maxAttempts) {
                decision = SettlementDecision.failed(
                        "RETRY_EXHAUSTED", "Settlement failed after " + attempt + " attempts");
            } else {
                log.warn("Transient simulator failure for transfer {} (attempt {}): {}",
                        transferId, attempt, ex.getMessage());
                stateService.release(transferId);
                return SettlementProcessingService.ProcessingOutcome.RETRY_LATER;
            }
        }

        boolean finalized = finalizationTxService.finalizeAndEnqueueWebhook(transferId, decision, config);
        if (!finalized) {
            return SettlementProcessingService.ProcessingOutcome.SKIPPED;
        }
        return decision.outcome() == SettlementDecision.Outcome.SETTLED
                ? SettlementProcessingService.ProcessingOutcome.SETTLED
                : SettlementProcessingService.ProcessingOutcome.FAILED;
    }

    private SettlementDecision evaluateTransfer(SettlementTransfer t, SimulatorConfigDto config) {
        if (t.getAmount() == null || t.getAmount() <= 0) {
            return SettlementDecision.failed("INVALID_AMOUNT", "Amount must be positive");
        }
        if (t.getAmount() > maxAmount) {
            return SettlementDecision.failed("AMOUNT_LIMIT_EXCEEDED", "Amount exceeds maximum clearing limit");
        }
        if (!"IRR".equals(t.getCurrency())) {
            return SettlementDecision.failed("INVALID_CURRENCY", "Only IRR is supported");
        }
        if (t.getDestinationIban() == null || !IR_IBAN.matcher(t.getDestinationIban()).matches()) {
            return SettlementDecision.failed("INVALID_DESTINATION_IBAN", "Destination IBAN must be IR followed by 24 digits");
        }
        if (t.getDestinationIban().endsWith("0000")) {
            return SettlementDecision.failed(
                    "DESTINATION_BANK_REJECTED",
                    "Destination IBAN ending with 0000 rejected per STL-BR-01");
        }

        double transientRate = config.transientFailureRate() != null ? config.transientFailureRate() : 0.0;
        double failureRate = config.failureRate() != null ? config.failureRate() : 0.0;
        if (transientRate > 0.0 || failureRate > 0.0) {
            double draw = random.nextDouble();
            if (draw < transientRate) {
                throw new IllegalStateException("Simulated transient clearing error");
            }
            if (draw < transientRate + failureRate) {
                return SettlementDecision.failed("DESTINATION_BANK_REJECTED", "Simulated destination bank rejection");
            }
        }
        return SettlementDecision.settled();
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }
}
