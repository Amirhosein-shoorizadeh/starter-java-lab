package edu.softwarelab.starter.engine;

import edu.softwarelab.starter.config.FaultSimulatorSettings;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.random.RandomGenerator;

public final class ScriptedNetworkFaultSimulator extends NetworkFaultSimulator {
    private final RandomGenerator random;
    private final List<Long> delays = new ArrayList<>();

    public ScriptedNetworkFaultSimulator(FaultSimulatorSettings settings, RandomGenerator random) {
        super(settings);
        this.random = random;
    }

    @Override
    public Optional<SimulatedFailure> beforeExecution(Engine engine) throws InterruptedException {
        return beforeExecution(engine, random, delays::add);
    }

    public List<Long> delays() {
        return List.copyOf(delays);
    }
}
