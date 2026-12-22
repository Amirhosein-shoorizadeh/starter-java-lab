package edu.softwarelab.starter.exception;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * خطای قرارداد تکرارناپذیری: وقتی کلید یکتا (idempotency_key یا transaction_id)
 * با محتوای متفاوت درخواست دوباره ارسال شود.
 */
public class IdempotencyConflictException extends RuntimeException {

    public static final String CODE_KEY_REUSED = "IDEMPOTENCY_KEY_REUSED";
    public static final String CODE_TRANSACTION_CONFLICT = "TRANSACTION_ID_CONFLICT";
    public static final String CODE_IN_PROGRESS = "CONFLICT";
    public static final int HTTP_STATUS = 409;

    private final String code;
    private final String idempotencyKey;
    private final UUID transactionId;
    private final String correlationId;

    public IdempotencyConflictException(
            String code,
            String detail,
            String idempotencyKey,
            UUID transactionId,
            String correlationId) {
        super(detail);
        this.code = code;
        this.idempotencyKey = idempotencyKey;
        this.transactionId = transactionId;
        this.correlationId = correlationId;
    }

    public static IdempotencyConflictException keyReused(
            String idempotencyKey,
            UUID transactionId,
            String correlationId,
            String detail) {
        return new IdempotencyConflictException(CODE_KEY_REUSED, detail, idempotencyKey, transactionId, correlationId);
    }

    public static IdempotencyConflictException transactionConflict(
            String idempotencyKey,
            UUID transactionId,
            String correlationId,
            String detail) {
        return new IdempotencyConflictException(CODE_TRANSACTION_CONFLICT, detail, idempotencyKey, transactionId, correlationId);
    }

    public static IdempotencyConflictException inProgress(
            String idempotencyKey,
            UUID transactionId,
            String correlationId,
            String detail) {
        return new IdempotencyConflictException(CODE_IN_PROGRESS, detail, idempotencyKey, transactionId, correlationId);
    }

    public String getCode() {
        return code;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public UUID getTransactionId() {
        return transactionId;
    }

    public String getCorrelationId() {
        return correlationId;
    }

    public Map<String, Object> toProblemBody(String fallbackCorrelationId) {
        String resolvedCorrelationId = (correlationId != null && !correlationId.isBlank())
                ? correlationId
                : (fallbackCorrelationId != null && !fallbackCorrelationId.isBlank()
                        ? fallbackCorrelationId
                        : UUID.randomUUID().toString());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", "https://errors.labbank.example/idempotency-conflict");
        body.put("title", "Idempotency Conflict");
        body.put("status", HTTP_STATUS);
        body.put("code", code);
        body.put("detail", getMessage());
        body.put("correlation_id", resolvedCorrelationId);
        return body;
    }
}
