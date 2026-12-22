package edu.softwarelab.starter.consumer;

import edu.softwarelab.starter.dto.ExecuteExternalTransfer;
import edu.softwarelab.starter.exception.ValidationException;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * مدیریت پیام‌های نامعتبر دریافتی از Kafka مطابق سیاست خطای توافق‌شده (ثبت رویداد خطا با
 * کد VALIDATION_ERROR و عدم ذخیره‌ی رکورد ناقص در دیتابیس، بدون انتشار نتیجه به تاپیک‌ها).
 */
@Component
public class InvalidTransferErrorHandler {

    private static final Logger log = LoggerFactory.getLogger(InvalidTransferErrorHandler.class);

    public void handleInvalidCommand(
            ExecuteExternalTransfer command,
            String recordKey,
            String topic,
            Integer partition,
            Long offset,
            String correlationId,
            ValidationException ex) {
        String txId = command != null && command.getTransactionId() != null
                ? command.getTransactionId().toString()
                : recordKey;
        log.warn("Rejected invalid ExecuteExternalTransfer message: code=VALIDATION_ERROR, field={}, detail={}, "
                        + "transaction_id={}, correlation_id={}, topic={}, partition={}, offset={}",
                ex.field(), ex.getMessage(), txId, correlationId, topic, partition, offset);
    }

    public void handleUnreadableRecord(ConsumerRecord<?, ?> record, Exception ex) {
        String topic = record != null ? record.topic() : "unknown";
        int partition = record != null ? record.partition() : -1;
        long offset = record != null ? record.offset() : -1L;
        Object key = record != null ? record.key() : null;
        Throwable root = rootCause(ex);
        log.warn("Rejected unreadable Kafka transfer record: code=VALIDATION_ERROR, detail={}, key={}, "
                        + "topic={}, partition={}, offset={}",
                root.getMessage(), key, topic, partition, offset);
    }

    public static boolean isValidationOrConversionFailure(Throwable ex) {
        Throwable current = ex;
        while (current != null) {
            if (current instanceof ValidationException
                    || current instanceof IllegalArgumentException
                    || current instanceof org.springframework.messaging.converter.MessageConversionException
                    || current instanceof org.springframework.kafka.support.serializer.DeserializationException) {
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
}
