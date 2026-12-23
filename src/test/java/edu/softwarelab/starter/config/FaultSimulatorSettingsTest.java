package edu.softwarelab.starter.config;

import static edu.softwarelab.starter.config.FaultSimulatorSettings.FailureType.CONNECTION_RESET;
import static edu.softwarelab.starter.config.FaultSimulatorSettings.FailureType.TIMEOUT;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.SystemEnvironmentPropertySource;

class FaultSimulatorSettingsTest {
    @Test
    void defaultsToDisabledWithNoFaultsOrDelay() {
        runner(Map.of()).run(context -> {
            FaultSimulatorSettings settings = context.getBean(FaultSimulatorSettings.class);
            assertThat(settings.enabled()).isFalse();
            assertThat(settings.rtgsPolicy()).isEqualTo(settings.achPolicy());
            assertThat(settings.rtgsPolicy()).isEqualTo(
                    new FaultSimulatorSettings.Policy(0, 0, 0, null));
        });
    }

    @Test
    void bindsEnvironmentAndAppliesOverridesPerField() {
        runner(Map.of(
                "ENABLED", "true",
                "DEFAULTS_FAILURE_PROBABILITY", "1",
                "DEFAULTS_MIN_DELAY_MS", "50",
                "DEFAULTS_MAX_DELAY_MS", "100",
                "DEFAULTS_FAILURE_TYPES", "TIMEOUT,CONNECTION_RESET",
                "RTGS_MAX_DELAY_MS", "150",
                "ACH_FAILURE_PROBABILITY", "0",
                "ACH_FAILURE_TYPES", ""
        )).run(context -> {
            FaultSimulatorSettings settings = context.getBean(FaultSimulatorSettings.class);
            assertThat(settings.enabled()).isTrue();
            assertThat(settings.rtgsPolicy().failureProbability()).isEqualTo(1);
            assertThat(settings.rtgsPolicy().minDelayMs()).isEqualTo(50);
            assertThat(settings.rtgsPolicy().maxDelayMs()).isEqualTo(150);
            assertThat(settings.rtgsPolicy().failureTypes()).containsExactly(TIMEOUT, CONNECTION_RESET);
            assertThat(settings.achPolicy().failureProbability()).isZero();
            assertThat(settings.achPolicy().maxDelayMs()).isEqualTo(100);
            assertThat(settings.achPolicy().failureTypes()).isEmpty();
        });
    }

    @ParameterizedTest
    @CsvSource({
            "DEFAULTS_FAILURE_PROBABILITY, 1.01, failure-probability must be between",
            "DEFAULTS_MIN_DELAY_MS, -1, delays must satisfy",
            "ACH_MIN_DELAY_MS, 1, Invalid fault simulator policy for ach",
            "RTGS_FAILURE_PROBABILITY, 0.5, failure-types must be set",
            "RTGS_FAILURE_TYPES, UNKNOWN_FAULT, UNKNOWN_FAULT"
    })
    void rejectsInvalidSettings(String variable, String value, String message) {
        runner(Map.of(variable, value)).run(context ->
                assertThat(context.getStartupFailure()).hasStackTraceContaining(message));
    }

    private ApplicationContextRunner runner(Map<String, Object> variables) {
        Map<String, Object> environment = new java.util.HashMap<>();
        variables.forEach((key, value) -> environment.put("SETTLEMENT_FAULT_SIMULATOR_" + key, value));
        return new ApplicationContextRunner()
                .withInitializer(context -> context.getEnvironment().getPropertySources()
                        .replace("systemEnvironment", new SystemEnvironmentPropertySource(
                                "systemEnvironment", environment)))
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withUserConfiguration(TestConfiguration.class);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(FaultSimulatorSettings.class)
    static class TestConfiguration {
    }
}
