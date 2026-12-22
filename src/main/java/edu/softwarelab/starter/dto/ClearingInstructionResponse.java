package edu.softwarelab.starter.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.UUID;

public record ClearingInstructionResponse(
        @JsonProperty("instruction_id") UUID instructionId,
        @JsonProperty("transfer_id") UUID transferId,
        String status) {
}
