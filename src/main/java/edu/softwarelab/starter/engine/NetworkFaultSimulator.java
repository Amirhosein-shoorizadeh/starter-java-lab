package edu.softwarelab.starter.engine;

import edu.softwarelab.starter.config.FaultSimulatorSettings;
import edu.softwarelab.starter.config.FaultSimulatorSettings.FailureType;
import edu.softwarelab.starter.config.FaultSimulatorSettings.Policy;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class NetworkFaultSimulator {
    private static final Logger log = LoggerFactory.getLogger(NetworkFaultSimulator.class);

    private final FaultSimulatorSettings settings;

    public NetworkFaultSimulator(FaultSimulatorSettings settings) {
        this.settings = settings;
    }

    public boolean isEnabled() {
        return settings.enabled();
    }

    public enum Engine { RTGS, ACH }

    public record SimulatedFailure(FailureType type, Instant occurredAt) {}

    /**
     * Applies the engine's delay before returning an optional simulated network event.
     * The event carries no settlement outcome, and an interrupted wait propagates to the caller.
     */
    public Optional<SimulatedFailure> beforeExecution(Engine engine) throws InterruptedException {
        return beforeExecution(engine, ThreadLocalRandom.current(), Thread::sleep);
    }

    Optional<SimulatedFailure> beforeExecution(Engine engine, RandomGenerator random, Delay delay)
            throws InterruptedException {
        if (!settings.enabled()) {
            return Optional.empty();
        }

        Policy policy = switch (engine) {
            case RTGS -> settings.rtgsPolicy();
            case ACH -> settings.achPolicy();
        };
        long delayMs = sampleDelay(policy.minDelayMs(), policy.maxDelayMs(), random);
        if (delayMs > 0) {
            delay.sleep(delayMs);
        }

        double probability = policy.failureProbability();
        if (probability == 0 || (probability < 1 && random.nextDouble() >= probability)) {
            return Optional.empty();
        }

        FailureType type = policy.failureTypes().get(random.nextInt(policy.failureTypes().size()));
        SimulatedFailure failure = new SimulatedFailure(type, Instant.now());
        log.warn("simulated_network_failure engine={} type={} occurredAt={}", engine, type, failure.occurredAt());
        return Optional.of(failure);
    }

    private static long sampleDelay(long min, long max, RandomGenerator random) {
        if (min == max) {
            return min;
        }
        if (max == Long.MAX_VALUE) {
            return random.nextLong(min - 1, max) + 1;
        }
        return random.nextLong(min, max + 1);
    }

    @FunctionalInterface
    interface Delay {
        void sleep(long milliseconds) throws InterruptedException;
    }
}
