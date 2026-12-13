package edu.softwarelab.starter.service;

import edu.softwarelab.starter.client.S3WebhookClient;
import edu.softwarelab.starter.exception.UpstreamClientRejectedException;
import edu.softwarelab.starter.exception.UpstreamException;
import edu.softwarelab.starter.resilience.ResilientHttpExecutor.HttpExecutionResult;
import edu.softwarelab.starter.service.OutboxLeaseTxService.OutboxRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * رله‌ی پس‌زمینه‌ی Outbox برای ارسال مطمئن Webhook به S3 (STL-FR-06) تا دریافت 2xx.
 */
@Component
public class WebhookOutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(WebhookOutboxRelay.class);
    private static final int BATCH_SIZE = 10;
    private static final int LEASE_SECONDS = 30;
    private static final int MAX_RELAY_BACKOFF_SECONDS = 30;

    private final OutboxLeaseTxService leaseTxService;
    private final S3WebhookClient s3WebhookClient;
    private final SimulatorConfigService simulatorConfigService;
    private final boolean relayEnabled;

    public WebhookOutboxRelay(
            OutboxLeaseTxService leaseTxService,
            S3WebhookClient s3WebhookClient,
            SimulatorConfigService simulatorConfigService,
            @Value("${settlement.webhook.relay-enabled:true}") boolean relayEnabled) {
        this.leaseTxService = leaseTxService;
        this.s3WebhookClient = s3WebhookClient;
        this.simulatorConfigService = simulatorConfigService;
        this.relayEnabled = relayEnabled;
    }

    @Scheduled(fixedDelayString = "${settlement.webhook.relay-interval-ms:500}")
    public void scheduledPoll() {
        if (!relayEnabled) {
            return;
        }
        pollAndDeliver();
    }

    /** اجرای یک چرخه‌ی ارسال پیام‌های منتشرنشده‌ی Outbox. */
    public int pollAndDeliver() {
        List<OutboxRow> claimed = leaseTxService.claimDueRows(BATCH_SIZE, LEASE_SECONDS);
        int delivered = 0;

        for (OutboxRow row : claimed) {
            try {
                HttpExecutionResult result = s3WebhookClient.sendSettlementWebhook(
                        row.eventId(),
                        row.payloadJson(),
                        row.correlationId());

                if (Boolean.TRUE.equals(simulatorConfigService.getConfig().duplicateWebhooks())
                        && WebhookOutboxService.ROUTING_KEY_WEBHOOK_S3.equals(row.routingKey())) {
                    log.info("Sending simulated duplicate webhook with identical X-LabBank-Event-Id={}, X-Correlation-ID={}",
                            row.eventId(), row.correlationId());
                    try {
                        s3WebhookClient.sendSettlementWebhook(
                                row.eventId(),
                                row.payloadJson(),
                                row.correlationId());
                    } catch (RuntimeException dupEx) {
                        log.warn("Duplicate webhook delivery encountered error (primary succeeded): event_id={}, error={}",
                                row.eventId(), dupEx.getMessage());
                    }
                }

                leaseTxService.markPublished(row.id(), result.attemptsUsed());
                delivered++;
                log.info("Outbox webhook delivered: outbox_id={}, event_id={}, status={}, X-Correlation-ID={}",
                        row.id(), row.eventId(), result.statusCode(), row.correlationId());

            } catch (UpstreamException ex) {
                int nextBackoffSec = Math.min(
                        MAX_RELAY_BACKOFF_SECONDS,
                        1 << Math.min(4, Math.max(0, row.attemptCount())));
                leaseTxService.markFailedAttempt(row.id(), ex.getAttemptsUsed(), nextBackoffSec, ex.getMessage());
                log.warn("Outbox webhook delivery deferred (will retry in {}s): outbox_id={}, event_id={}, code={}, X-Correlation-ID={}",
                        nextBackoffSec, row.id(), row.eventId(), ex.getCode(), row.correlationId());

            } catch (UpstreamClientRejectedException ex) {
                leaseTxService.markFailedAttempt(row.id(), 1, 3600, "Rejected HTTP " + ex.getStatusCode());
                log.error("Outbox webhook permanently rejected with 4xx: outbox_id={}, event_id={}, status={}, X-Correlation-ID={}",
                        row.id(), row.eventId(), ex.getStatusCode(), row.correlationId());
            }
        }
        return delivered;
    }
}
