package edu.softwarelab.starter.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.UUID;

/**
 * درخواست ثبت دستور تسویه‌ی بیرونی روی POST /api/v1/clearing-instructions.
 */
public record ClearingInstructionRequest(
        @JsonProperty("transaction_id")
        @JsonAlias({"transfer_id", "transactionId"})
        UUID transactionId,

        @JsonProperty("source_iban")
        @JsonAlias({"sourceIban"})
        String sourceIban,

        @JsonProperty("destination_iban")
        @JsonAlias({"dest_iban", "destinationIban"})
        String destinationIban,

        @JsonProperty("amount")
        Long amount,

        @JsonProperty("currency")
        String currency,

        @JsonProperty("settlement_type")
        @JsonAlias({"settlementType"})
        String settlementType
) {
}
