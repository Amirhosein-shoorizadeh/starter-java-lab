package edu.softwarelab.starter.consumer;

import edu.softwarelab.starter.dto.ExecuteExternalTransfer;
import edu.softwarelab.starter.exception.ValidationException;
import edu.softwarelab.starter.kafka.KafkaTopics;
import edu.softwarelab.starter.service.KafkaTransferIngestionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Component;

@Component
public class SettlementKafkaConsumer {

    private static final Logger log = LoggerFactory.getLogger(SettlementKafkaConsumer.class);

    private final KafkaTransferIngestionService ingestionService;
    private final InvalidTransferErrorHandler invalidTransferErrorHandler;

    public SettlementKafkaConsumer(
            KafkaTransferIngestionService ingestionService,
            InvalidTransferErrorHandler invalidTransferErrorHandler) {
        this.ingestionService = ingestionService;
        this.invalidTransferErrorHandler = invalidTransferErrorHandler;
    }

    @KafkaListener(
            topics = KafkaTopics.CMD_EXECUTE_TRANSFER,
            groupId = "s5-stl-group",
            containerFactory = "s3ListenerFactory"
    )
    public void consumeExecuteTransfer(
            @Payload(required = false) ExecuteExternalTransfer command,
            @Header(value = KafkaHeaders.RECEIVED_KEY, required = false) String recordKey,
            @Header(value = "X-Correlation-ID", required = false) String correlationIdHeader,
            @Header(value = KafkaHeaders.RECEIVED_TOPIC, required = false) String topic,
            @Header(value = KafkaHeaders.RECEIVED_PARTITION, required = false) Integer partition,
            @Header(value = KafkaHeaders.OFFSET, required = false) Long offset,
            Acknowledgment acknowledgment) {

        String correlationId = resolveCorrelationId(command, correlationIdHeader);
        if (correlationId != null) {
            MDC.put("correlation_id", correlationId);
        }

        try {
            log.info("Received ExecuteExternalTransfer command: key={}, topic={}, partition={}, offset={}",
                    recordKey, topic, partition, offset);
            try {
                ingestionService.ingestFromKafka(command, recordKey);
                if (acknowledgment != null) {
                    acknowledgment.acknowledge();
                }
            } catch (ValidationException ex) {
                invalidTransferErrorHandler.handleInvalidCommand(
                        command, recordKey, topic, partition, offset, correlationId, ex);
                if (acknowledgment != null) {
                    acknowledgment.acknowledge();
                }
            }
        } finally {
            MDC.clear();
        }
    }

    private static String resolveCorrelationId(ExecuteExternalTransfer command, String headerValue) {
        if (command != null && command.getCorrelationId() != null && !command.getCorrelationId().isBlank()) {
            return command.getCorrelationId();
        }
        return (headerValue != null && !headerValue.isBlank()) ? headerValue : null;
    }
}