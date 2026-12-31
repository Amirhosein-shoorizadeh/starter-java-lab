package edu.softwarelab.starter.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class InquireExternalTransferResult {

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
    private String producer = "S5-STL";

    @JsonProperty("message_type")
    private String messageType = "InquireExternalTransferResult.v3";

    @JsonProperty("operation_id")
    private UUID operationId;

    @JsonProperty("outcome")
    private String outcome; // APPLIED, REJECTED, UNKNOWN

    @JsonProperty("data")
    private ExecuteExternalTransferResult.ResultData data;

    @JsonProperty("error")
    private ExecuteExternalTransferResult.OperationError error;
}
