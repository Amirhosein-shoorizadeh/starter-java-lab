package edu.softwarelab.starter.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import edu.softwarelab.starter.validation.StrictLongDeserializer;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.UUID;

@Data
public class ExecuteExternalTransfer {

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
    private String messageType = "ExecuteExternalTransfer.v3";

    @JsonProperty("operation_id")
    private UUID operationId;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonProperty("settlement_type")
    private String settlementType;

    @JsonProperty("data")
    private TransferData data;

    public String resolveSettlementType() {
        if (data != null && data.getSettlementType() != null && !data.getSettlementType().isBlank()) {
            return data.getSettlementType();
        }
        return settlementType;
    }

    @Data
    public static class TransferData {
        @JsonProperty("dest_iban")
        private String destIban;

        @JsonProperty("amount")
        @JsonDeserialize(using = StrictLongDeserializer.class)
        private Long amount;

        @JsonProperty("currency")
        private String currency = "IRR";

        @JsonInclude(JsonInclude.Include.NON_NULL)
        @JsonProperty("settlement_type")
        private String settlementType;
    }
}