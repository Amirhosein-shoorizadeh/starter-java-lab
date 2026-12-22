package edu.softwarelab.starter.scheduler;

import edu.softwarelab.starter.service.SettlementProcessingService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "settlement.worker.enabled", havingValue = "true", matchIfMissing = true)
public class SettlementBatchWorker {

    private static final Logger log = LoggerFactory.getLogger(SettlementBatchWorker.class);
    private final SettlementProcessingService processing;

    public SettlementBatchWorker(SettlementProcessingService processing) {
        this.processing = processing;
    }

    @Scheduled(fixedDelayString = "${settlement.worker.fixed-delay-ms:1000}")
    public void processPending() {
        try {
            int recovered = processing.recoverStuck();
            if (recovered > 0) log.warn("Released {} stale settlement claims", recovered);
            int claimed = processing.processPendingBatch(100);
            if (claimed > 0) log.info("Batch worker claimed {} settlement instructions", claimed);
        } catch (RuntimeException exception) {
            log.error("Settlement batch worker failed; pending rows remain recoverable", exception);
        }
    }
}
