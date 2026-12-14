package edu.softwarelab.starter.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.UUID;

public record ClearingInstructionStatus(
        @JsonProperty("transfer_id") UUID transferId,
        String status,
        @JsonProperty("destination_iban") String destinationIban,
        Long amount,
        String currency,
        @JsonProperty("failure_code") String failureCode,
        @JsonProperty("failure_reason") String failureReason) {
}
