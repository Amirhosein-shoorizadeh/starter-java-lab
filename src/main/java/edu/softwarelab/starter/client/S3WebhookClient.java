package edu.softwarelab.starter.client;

import edu.softwarelab.starter.resilience.ResilientHttpExecutor;
import edu.softwarelab.starter.resilience.ResilientHttpExecutor.HttpExecutionResult;
import edu.softwarelab.starter.resilience.UpstreamResilienceProperties;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * کلاینت HTTP ارسال Webhook نتیجه‌ی تسویه به S3 با Timeout، Retry و سرآیند ثابت X-LabBank-Event-Id.
 */
@Component
public class S3WebhookClient {

    public static final String EVENT_ID_HEADER = "X-LabBank-Event-Id";
    public static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";
    public static final String DESTINATION_NAME = "S3-payment-webhook";

    private final ResilientHttpExecutor executor;
    private final UpstreamResilienceProperties properties;

    public S3WebhookClient(ResilientHttpExecutor executor, UpstreamResilienceProperties properties) {
        this.executor = executor;
        this.properties = properties;
    }

    public HttpExecutionResult sendSettlementWebhook(UUID eventId, String payloadJson, String correlationId) {
        Map<String, String> headers = new LinkedHashMap<>();
        String eventIdStr = eventId.toString();
        headers.put(EVENT_ID_HEADER, eventIdStr);
        headers.put(IDEMPOTENCY_KEY_HEADER, eventIdStr);
        return executor.postJson(
                DESTINATION_NAME,
                properties.getS3(),
                null,
                payloadJson,
                headers,
                correlationId);
    }
}
