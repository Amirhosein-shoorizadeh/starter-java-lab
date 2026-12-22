package edu.softwarelab.starter.service;

import edu.softwarelab.starter.dto.SimulatorConfigDto;
import edu.softwarelab.starter.engine.SettlementDecision;
import edu.softwarelab.starter.entity.SettlementStatus;
import edu.softwarelab.starter.entity.SettlementTransfer;
import edu.softwarelab.starter.repository.SettlementTransferRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * مرز تراکنش واحد برای نهایی‌سازی وضعیت دستور تسویه و ثبت رخداد Webhook در جدول outbox.
 * هیچ فراخوانی شبکه‌ای درون این تراکنش انجام نمی‌شود.
 */
@Service
public class SettlementFinalizationTxService {

    private static final Logger log = LoggerFactory.getLogger(SettlementFinalizationTxService.class);
    private static final int MAX_REASON_LENGTH = 255;

    private final SettlementTransferRepository repository;
    private final WebhookOutboxService outboxService;
    private final Clock clock;

    public SettlementFinalizationTxService(
            SettlementTransferRepository repository,
            WebhookOutboxService outboxService,
            Clock clock) {
        this.repository = repository;
        this.outboxService = outboxService;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean finalizeAndEnqueueWebhook(
            UUID transferId,
            SettlementDecision decision,
            SimulatorConfigDto simulatorConfig) {

        OffsetDateTime now = OffsetDateTime.now(clock);
        String finalStatus = decision.outcome() == SettlementDecision.Outcome.SETTLED
                ? SettlementStatus.SETTLED
                : SettlementStatus.FAILED;

        int updated = repository.finalizeTransfer(
                transferId,
                finalStatus,
                now,
                decision.failureCode(),
                truncate(decision.failureReason()));

        if (updated != 1) {
            return false;
        }

        SettlementTransfer finalized = repository.findById(transferId)
                .orElseThrow(() -> new IllegalStateException("Finalized transfer disappeared: " + transferId));

        String eventType = SettlementStatus.SETTLED.equals(finalStatus)
                ? "ClearingSettled"
                : "ClearingRejected";

        UUID primaryEventId = outboxService.enqueueSettlementCallback(
                finalized,
                eventType,
                finalStatus,
                now,
                now);

        log.info("Finalized transfer {} as {} and queued outbox webhook event_id={}, X-Correlation-ID={}",
                transferId, finalStatus, primaryEventId, finalized.getCorrelationId());

        if (simulatorConfig != null && Boolean.TRUE.equals(simulatorConfig.outOfOrder())) {
            UUID staleEventId = outboxService.enqueueSettlementCallback(
                    finalized,
                    "ClearingProcessing",
                    SettlementStatus.PROCESSING,
                    now.minusSeconds(60),
                    now.plus(Duration.ofMillis(200)));
            log.info("Queued simulated out-of-order webhook event_id={} for transfer={}, X-Correlation-ID={}",
                    staleEventId, transferId, finalized.getCorrelationId());
        }

        return true;
    }

    private static String truncate(String value) {
        if (value == null || value.length() <= MAX_REASON_LENGTH) {
            return value;
        }
        return value.substring(0, MAX_REASON_LENGTH);
    }
}
