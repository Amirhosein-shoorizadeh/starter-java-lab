package edu.softwarelab.starter.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import edu.softwarelab.starter.entity.SettlementTransfer;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * پاسخ استاندارد دستور تسویه‌ی بیرونی برای POST/GET /api/v1/clearing-instructions.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ClearingInstructionResponse(
        @JsonProperty("instruction_id") UUID instructionId,
        @JsonProperty("transaction_id") UUID transactionId,
        @JsonProperty("external_reference") String externalReference,
        @JsonProperty("idempotency_key") String idempotencyKey,
        @JsonProperty("correlation_id") String correlationId,
        @JsonProperty("source_iban") String sourceIban,
        @JsonProperty("destination_iban") String destinationIban,
        @JsonProperty("amount") Long amount,
        @JsonProperty("currency") String currency,
        @JsonProperty("settlement_type") String settlementType,
        @JsonProperty("status") String status,
        @JsonProperty("failure_code") String failureCode,
        @JsonProperty("failure_reason") String failureReason,
        @JsonProperty("ledger_status") String ledgerStatus,
        @JsonProperty("created_at") OffsetDateTime createdAt,
        @JsonProperty("settled_at") OffsetDateTime settledAt
) {

    public static ClearingInstructionResponse from(SettlementTransfer t) {
        return new ClearingInstructionResponse(
                t.getId(),
                t.getId(),
                t.getExternalReference(),
                t.getIdempotencyKey(),
                t.getCorrelationId(),
                t.getSourceIban(),
                t.getDestinationIban(),
                t.getAmount(),
                t.getCurrency(),
                t.getSettlementType(),
                t.getStatus(),
                t.getFailureCode(),
                t.getFailureReason(),
                t.getLedgerStatus(),
                t.getCreatedAt(),
                t.getSettledAt()
        );
    }
}
