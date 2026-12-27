package edu.softwarelab.starter.dto;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import edu.softwarelab.starter.validation.StrictAmountDeserializer;

import java.math.BigDecimal;

public record RtgsRequest(
        String transactionId,
        String sourceIban,
        String destinationIban,
        @JsonDeserialize(using = StrictAmountDeserializer.class) BigDecimal amount,
        String description
) {}