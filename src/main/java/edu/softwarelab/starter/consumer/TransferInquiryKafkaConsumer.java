package edu.softwarelab.starter.consumer;

import edu.softwarelab.starter.dto.ExecuteExternalTransferResult;
import edu.softwarelab.starter.dto.InquireExternalTransfer;
import edu.softwarelab.starter.dto.InquireExternalTransferResult;
import edu.softwarelab.starter.entity.SettlementStatus;
import edu.softwarelab.starter.entity.SettlementTransfer;
import edu.softwarelab.starter.kafka.KafkaTopics;
import edu.softwarelab.starter.producer.SettlementKafkaProducer;
import edu.softwarelab.starter.repository.SettlementTransferRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Component
public class TransferInquiryKafkaConsumer {

    private static final Logger log = LoggerFactory.getLogger(TransferInquiryKafkaConsumer.class);

    private final SettlementTransferRepository repository;
    private final SettlementKafkaProducer s3Producer;
    private final Clock clock;

    public TransferInquiryKafkaConsumer(
            SettlementTransferRepository repository,
            SettlementKafkaProducer s3Producer,
            Clock clock) {
        this.repository = repository;
        this.s3Producer = s3Producer;
        this.clock = clock;
    }

    @KafkaListener(
            topics = KafkaTopics.CMD_INQUIRE_TRANSFER,
            groupId = "s5-stl-inquire-group",
            containerFactory = "s3ListenerFactory"
    )
    public void consumeInquireTransfer(
            @Payload(required = false) InquireExternalTransfer command,
            @Header(value = KafkaHeaders.RECEIVED_KEY, required = false) String recordKey,
            @Header(value = "X-Correlation-ID", required = false) String correlationIdHeader,
            Acknowledgment acknowledgment) {

        String correlationId = resolveCorrelationId(command, correlationIdHeader);
        if (correlationId != null) {
            MDC.put("correlation_id", correlationId);
        }

        try {
            UUID txId = command != null && command.getTransactionId() != null
                    ? command.getTransactionId()
                    : parseUuid(recordKey);

            if (txId == null) {
                log.warn("Ignored InquireExternalTransfer without transaction_id: key={}", recordKey);
                acknowledge(acknowledgment);
                return;
            }

            if (recordKey != null && !recordKey.isBlank() && !recordKey.trim().equals(txId.toString())) {
                sendRejected(command, txId, correlationId, 400, "VALIDATION_ERROR",
                        "Kafka record key must match transaction_id");
                acknowledge(acknowledgment);
                return;
            }

            SettlementTransfer transfer = repository.findById(txId).orElse(null);
            if (transfer == null) {
                sendRejected(command, txId, correlationId, 404, "NOT_FOUND",
                        "Transfer not found for transaction_id=" + txId);
            } else {
                sendSnapshot(command, transfer, correlationId);
            }
            acknowledge(acknowledgment);
        } finally {
            MDC.clear();
        }
    }

    private void sendSnapshot(InquireExternalTransfer command, SettlementTransfer transfer, String correlationId) {
        InquireExternalTransferResult reply = new InquireExternalTransferResult();
        reply.setMessageId(UUID.randomUUID());
        reply.setTransactionId(transfer.getId());
        reply.setCorrelationId(correlationId != null ? correlationId : transfer.getCorrelationId());
        reply.setCausationId(command != null ? command.getMessageId() : null);
        reply.setOccurredAt(OffsetDateTime.now(clock));
        reply.setOperationId(command != null ? command.getOperationId() : null);
        reply.setOutcome("APPLIED");

        ExecuteExternalTransferResult.ResultData data = new ExecuteExternalTransferResult.ResultData();
        data.setDestIban(transfer.getDestinationIban());
        data.setAmount(transfer.getAmount());
        data.setCurrency(transfer.getCurrency());
        data.setExternalReference(transfer.getId().toString());
        data.setStatus(normalizeInquiryStatus(transfer.getStatus()));
        data.setUpdatedAt(transfer.getSettledAt() != null ? transfer.getSettledAt() : transfer.getCreatedAt());
        reply.setData(data);

        publishAndAwait(reply);
    }

    private void sendRejected(
            InquireExternalTransfer command,
            UUID txId,
            String correlationId,
            int status,
            String code,
            String detail) {
        String effectiveCorrelationId = correlationId != null ? correlationId : txId.toString();
        InquireExternalTransferResult reply = new InquireExternalTransferResult();
        reply.setMessageId(UUID.randomUUID());
        reply.setTransactionId(txId);
        reply.setCorrelationId(effectiveCorrelationId);
        reply.setCausationId(command != null ? command.getMessageId() : null);
        reply.setOccurredAt(OffsetDateTime.now(clock));
        reply.setOperationId(command != null ? command.getOperationId() : null);
        reply.setOutcome("REJECTED");

        ExecuteExternalTransferResult.OperationError error = new ExecuteExternalTransferResult.OperationError();
        error.setCode(code);
        error.setRetryable(false);
        error.setPublicMessage(detail);

        ExecuteExternalTransferResult.Problem problem = new ExecuteExternalTransferResult.Problem();
        problem.setType("NOT_FOUND".equals(code)
                ? "https://errors.labbank.example/not-found"
                : "https://errors.labbank.example/validation-error");
        problem.setTitle("Rejected inquiry");
        problem.setStatus(status);
        problem.setCode(code);
        problem.setDetail(detail);
        problem.setCorrelationId(effectiveCorrelationId);
        error.setProblem(problem);
        reply.setError(error);

        publishAndAwait(reply);
    }

    private void publishAndAwait(InquireExternalTransferResult reply) {
        try {
            s3Producer.sendInquireResult(reply).get(5, TimeUnit.SECONDS);
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("Failed to publish inquiry reply for transaction_id=" + reply.getTransactionId(), ex);
        }
    }

    private static String normalizeInquiryStatus(String status) {
        if (SettlementStatus.PENDING.equals(status)) {
            return SettlementStatus.ACCEPTED;
        }
        if (SettlementStatus.SETTLED_CONFIRMED.equals(status)) {
            return SettlementStatus.SETTLED;
        }
        return status;
    }

    private static void acknowledge(Acknowledgment acknowledgment) {
        if (acknowledgment != null) {
            acknowledgment.acknowledge();
        }
    }

    private static String resolveCorrelationId(InquireExternalTransfer command, String headerValue) {
        if (command != null && command.getCorrelationId() != null && !command.getCorrelationId().isBlank()) {
            return command.getCorrelationId();
        }
        return (headerValue != null && !headerValue.isBlank()) ? headerValue : null;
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
}
