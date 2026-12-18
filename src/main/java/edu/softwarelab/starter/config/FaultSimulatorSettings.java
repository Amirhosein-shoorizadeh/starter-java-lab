package edu.softwarelab.starter.config;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("settlement.fault-simulator")
public record FaultSimulatorSettings(
        boolean enabled,
        @DefaultValue Policy defaults,
        @DefaultValue PolicyOverride rtgs,
        @DefaultValue PolicyOverride ach) {

    public FaultSimulatorSettings {
        rtgs.resolve(defaults, "rtgs");
        ach.resolve(defaults, "ach");
    }

    public Policy rtgsPolicy() {
        return rtgs.resolve(defaults, "rtgs");
    }

    public Policy achPolicy() {
        return ach.resolve(defaults, "ach");
    }

    public enum FailureType {
        CONNECTION_RESET,
        TRANSIENT_NETWORK_ERROR,
        TIMEOUT
    }

    public record Policy(double failureProbability, long minDelayMs, long maxDelayMs,
                         List<FailureType> failureTypes) {
        public Policy {
            failureTypes = failureTypes == null ? List.of() : List.copyOf(failureTypes);
            if (!Double.isFinite(failureProbability) || failureProbability < 0 || failureProbability > 1) {
                throw new IllegalArgumentException("failure-probability must be between 0 and 1");
            }
            if (minDelayMs < 0 || maxDelayMs < minDelayMs) {
                throw new IllegalArgumentException("delays must satisfy 0 <= min-delay-ms <= max-delay-ms");
            }
            if (failureProbability > 0 && failureTypes.isEmpty()) {
                throw new IllegalArgumentException("failure-types must be set when failure-probability is positive");
            }
        }
    }

    public record PolicyOverride(Double failureProbability, Long minDelayMs, Long maxDelayMs,
                                 List<FailureType> failureTypes) {
        public PolicyOverride {
            failureTypes = failureTypes == null ? null : List.copyOf(failureTypes);
        }

        private Policy resolve(Policy defaults, String engine) {
            try {
                return new Policy(
                        failureProbability == null ? defaults.failureProbability() : failureProbability,
                        minDelayMs == null ? defaults.minDelayMs() : minDelayMs,
                        maxDelayMs == null ? defaults.maxDelayMs() : maxDelayMs,
                        failureTypes == null ? defaults.failureTypes() : failureTypes);
            } catch (IllegalArgumentException exception) {
                throw new IllegalArgumentException("Invalid fault simulator policy for " + engine
                        + ": " + exception.getMessage(), exception);
            }
        }
    }
}
