package edu.softwarelab.starter.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;

@Data
public class InquireExternalTransfer {

    @JsonProperty("message_id")
    private UUID messageId;

    @JsonProperty("schema_version")
    private String schemaVersion = "3.0";

    @JsonProperty("transaction_id")
    private UUID transactionId;

    @JsonProperty("correlation_id")
    private String correlationId;

    @JsonProperty("causation_id")
    private UUID causationId;

    @JsonProperty("occurred_at")
    private OffsetDateTime occurredAt;

    @JsonProperty("producer")
    private String producer = "S3-PAY";

    @JsonProperty("message_type")
    private String messageType = "InquireExternalTransfer.v3";

    @JsonProperty("operation_id")
    private UUID operationId;

    @JsonProperty("data")
    private Map<String, Object> data;
}
