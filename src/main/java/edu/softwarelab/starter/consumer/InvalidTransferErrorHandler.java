package edu.softwarelab.starter.consumer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.softwarelab.starter.dto.ExecuteExternalTransfer;
import edu.softwarelab.starter.dto.ExecuteExternalTransferResult;
import edu.softwarelab.starter.exception.ValidationException;
import edu.softwarelab.starter.producer.SettlementKafkaProducer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.support.serializer.DeserializationException;
import org.springframework.messaging.converter.MessageConversionException;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * مدیریت پیام‌های نامعتبر دریافتی از Kafka:
 * بدون ذخیره‌ی رکورد ناقص در دیتابیس، و در صورت قابل تشخیص بودن transaction_id
 * ارسال رویداد REJECTED به S3 روی تاپیک نتیجه.
 */
@Component
public class InvalidTransferErrorHandler {

    private static final Logger log = LoggerFactory.getLogger(InvalidTransferErrorHandler.class);

    private final SettlementKafkaProducer s3Producer;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @Autowired
    public InvalidTransferErrorHandler(
            SettlementKafkaProducer s3Producer,
            ObjectMapper objectMapper,
            Clock clock) {
        this.s3Producer = s3Producer;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    public InvalidTransferErrorHandler() {
        this(null, new ObjectMapper(), Clock.systemUTC());
    }

    public void handleInvalidCommand(
            ExecuteExternalTransfer command,
            String recordKey,
            String topic,
            Integer partition,
            Long offset,
            String correlationId,
            ValidationException ex) {
        UUID txId = command != null && command.getTransactionId() != null
                ? command.getTransactionId()
                : parseUuid(recordKey);
        log.warn("Rejected invalid ExecuteExternalTransfer message: code=VALIDATION_ERROR, field={}, detail={}, "
                        + "transaction_id={}, correlation_id={}, topic={}, partition={}, offset={}",
                ex.field(), ex.getMessage(), txId, correlationId, topic, partition, offset);

        if (txId != null) {
            publishRejection(
                    txId,
                    correlationId != null ? correlationId : txId.toString(),
                    command != null ? command.getMessageId() : null,
                    command != null ? command.getOperationId() : null,
                    ex.getMessage());
        }
    }

    public void handleUnreadableRecord(ConsumerRecord<?, ?> record, Exception ex) {
        String topic = record != null ? record.topic() : "unknown";
        int partition = record != null ? record.partition() : -1;
        long offset = record != null ? record.offset() : -1L;
        Object key = record != null ? record.key() : null;
        Throwable root = rootCause(ex);
        String detail = root.getMessage() != null ? root.getMessage() : "Invalid transfer message";

        log.warn("Rejected unreadable Kafka transfer record: code=VALIDATION_ERROR, detail={}, key={}, "
                        + "topic={}, partition={}, offset={}",
                detail, key, topic, partition, offset);

        EnvelopeHint hint = extractEnvelopeHint(record);
        UUID txId = hint.transactionId() != null ? hint.transactionId() : parseUuid(key != null ? key.toString() : null);
        if (txId != null) {
            String correlationId = hint.correlationId() != null ? hint.correlationId() : txId.toString();
            publishRejection(txId, correlationId, hint.messageId(), hint.operationId(), detail);
        }
    }

    private void publishRejection(UUID txId, String correlationId, UUID causationId, UUID operationId, String detail) {
        if (s3Producer == null) {
            return;
        }
        ExecuteExternalTransferResult rejection = new ExecuteExternalTransferResult();
        rejection.setMessageId(UUID.randomUUID());
        rejection.setTransactionId(txId);
        rejection.setCorrelationId(correlationId);
        rejection.setCausationId(causationId);
        rejection.setOccurredAt(OffsetDateTime.now(clock));
        rejection.setOperationId(operationId);
        rejection.setOutcome("REJECTED");

        ExecuteExternalTransferResult.OperationError error = new ExecuteExternalTransferResult.OperationError();
        error.setCode("VALIDATION_ERROR");
        error.setRetryable(false);
        error.setPublicMessage(detail);

        ExecuteExternalTransferResult.Problem problem = new ExecuteExternalTransferResult.Problem();
        problem.setType("https://errors.labbank.example/validation-error");
        problem.setTitle("Rejected command");
        problem.setStatus(400);
        problem.setCode("VALIDATION_ERROR");
        problem.setDetail(detail);
        problem.setCorrelationId(correlationId);
        error.setProblem(problem);
        rejection.setError(error);

        try {
            s3Producer.sendTransferResult(rejection).get(5, TimeUnit.SECONDS);
        } catch (Exception sendEx) {
            if (sendEx instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.error("Failed to publish REJECTED reply for transaction_id={}: {}",
                    txId, sendEx.getMessage(), sendEx);
        }
    }

    private EnvelopeHint extractEnvelopeHint(ConsumerRecord<?, ?> record) {
        if (record == null || !(record.value() instanceof String raw) || raw.isBlank()) {
            return new EnvelopeHint(null, null, null, null);
        }
        try {
            JsonNode node = objectMapper.readTree(raw);
            return new EnvelopeHint(
                    parseUuid(node.path("transaction_id").asText(null)),
                    parseUuid(node.path("message_id").asText(null)),
                    parseUuid(node.path("operation_id").asText(null)),
                    blankToNull(node.path("correlation_id").asText(null)));
        } catch (Exception ignored) {
            return new EnvelopeHint(null, null, null, null);
        }
    }

    public static boolean isValidationOrConversionFailure(Throwable ex) {
        Throwable current = ex;
        while (current != null) {
            if (current instanceof ValidationException
                    || current instanceof IllegalArgumentException
                    || current instanceof MessageConversionException
                    || current instanceof DeserializationException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static Throwable rootCause(Throwable ex) {
        Throwable current = ex;
        while (current != null && current.getCause() != null) {
            current = current.getCause();
        }
        return current != null ? current : new IllegalStateException("Unknown error");
    }

    private static UUID parseUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value;
    }

    private record EnvelopeHint(UUID transactionId, UUID messageId, UUID operationId, String correlationId) { }
}
