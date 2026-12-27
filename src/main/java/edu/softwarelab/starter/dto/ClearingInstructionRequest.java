package edu.softwarelab.starter.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import edu.softwarelab.starter.validation.StrictLongDeserializer;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.util.UUID;

public record ClearingInstructionRequest(
        @NotNull @JsonProperty("transfer_id") UUID transferId,
        @NotBlank @JsonProperty("dest_iban") String destinationIban,
        @NotNull @Positive @JsonDeserialize(using = StrictLongDeserializer.class) Long amount,
        String currency) {
}
