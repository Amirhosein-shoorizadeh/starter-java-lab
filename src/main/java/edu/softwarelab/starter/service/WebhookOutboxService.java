package edu.softwarelab.starter.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.softwarelab.starter.entity.SettlementTransfer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * ثبت رخداد Webhook نتیجه‌ی تسویه در جدول outbox درون همان تراکنش پایگاه‌داده (Transactional Outbox).
 */
@Service
public class WebhookOutboxService {

    public static final String ROUTING_KEY_WEBHOOK_S3 = "webhook.s3.settlement-callback";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public WebhookOutboxService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    /**
     * این متد تماس شبکه‌ای ندارد و باید درون همان تراکنش تغییر وضعیت در settlement_transfers فراخوانی شود.
     */
    public UUID enqueueSettlementCallback(
            SettlementTransfer transfer,
            String eventType,
            String statusOverride,
            OffsetDateTime occurredAtOverride,
            OffsetDateTime nextAttemptAt) {

        UUID eventId = UUID.randomUUID();
        OffsetDateTime occurredAt = (occurredAtOverride != null ? occurredAtOverride : OffsetDateTime.now(ZoneOffset.UTC))
                .withOffsetSameInstant(ZoneOffset.UTC);
        OffsetDateTime scheduleAt = (nextAttemptAt != null ? nextAttemptAt : OffsetDateTime.now(ZoneOffset.UTC));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("instruction_id", transfer.getId().toString());
        data.put("transaction_id", transfer.getId().toString());
        data.put("external_reference", transfer.getExternalReference());
        data.put("destination_iban", transfer.getDestinationIban());
        data.put("amount", transfer.getAmount());
        data.put("currency", transfer.getCurrency());
        data.put("settlement_type", transfer.getSettlementType());
        data.put("status", statusOverride != null ? statusOverride : transfer.getStatus());
        data.put("failure_code", transfer.getFailureCode());
        data.put("failure_reason", transfer.getFailureReason());
        data.put("settled_at", transfer.getSettledAt() != null
                ? transfer.getSettledAt().withOffsetSameInstant(ZoneOffset.UTC).toString()
                : null);

        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("event_id", eventId.toString());
        envelope.put("event_type", eventType);
        envelope.put("event_version", 1);
        envelope.put("occurred_at", occurredAt.toString());
        envelope.put("producer", "settlement");
        envelope.put("correlation_id", transfer.getCorrelationId());
        envelope.put("aggregate_id", transfer.getId().toString());
        envelope.put("data", data);

        String payloadJson;
        try {
            payloadJson = objectMapper.writeValueAsString(envelope);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize webhook outbox payload", e);
        }

        jdbcTemplate.update(
                """
                INSERT INTO outbox (event_id, routing_key, payload, correlation_id, next_attempt_at)
                VALUES (?, ?, CAST(? AS jsonb), ?, ?)
                """,
                eventId,
                ROUTING_KEY_WEBHOOK_S3,
                payloadJson,
                transfer.getCorrelationId(),
                Timestamp.from(scheduleAt.toInstant()));

        return eventId;
    }

    public int countUnpublished() {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM outbox WHERE published_at IS NULL",
                Integer.class);
        return count != null ? count : 0;
    }

    public int countByAggregateId(UUID aggregateId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM outbox WHERE payload->>'aggregate_id' = ?",
                Integer.class,
                aggregateId.toString());
        return count != null ? count : 0;
    }
}
