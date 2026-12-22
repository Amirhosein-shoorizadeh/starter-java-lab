package edu.softwarelab.starter.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * پیکربندی شبیه‌ساز S5 (STL-FR-08 و STL-FR-09) برای آزمایش تاخیر، Webhook تکراری و خارج از ترتیب.
 */
public record SimulatorConfigDto(
        @JsonProperty("delay_ms") Long delayMs,
        @JsonProperty("duplicate_webhooks") Boolean duplicateWebhooks,
        @JsonProperty("out_of_order") Boolean outOfOrder,
        @JsonProperty("transient_failure_rate") Double transientFailureRate,
        @JsonProperty("failure_rate") Double failureRate
) {
}
