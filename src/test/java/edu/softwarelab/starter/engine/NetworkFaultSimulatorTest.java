package edu.softwarelab.starter.engine;

import static edu.softwarelab.starter.config.FaultSimulatorSettings.FailureType.CONNECTION_RESET;
import static edu.softwarelab.starter.config.FaultSimulatorSettings.FailureType.TIMEOUT;
import static edu.softwarelab.starter.engine.NetworkFaultSimulator.Engine.ACH;
import static edu.softwarelab.starter.engine.NetworkFaultSimulator.Engine.RTGS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import edu.softwarelab.starter.config.FaultSimulatorSettings;
import edu.softwarelab.starter.config.FaultSimulatorSettings.Policy;
import edu.softwarelab.starter.config.FaultSimulatorSettings.PolicyOverride;
import java.util.List;
import java.util.random.RandomGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class NetworkFaultSimulatorTest {
    private final RandomGenerator random = mock(RandomGenerator.class);
    private final NetworkFaultSimulator.Delay delay = mock(NetworkFaultSimulator.Delay.class);

    @Test
    void disabledSkipsDelayAndFaultSelection(CapturedOutput output) throws InterruptedException {
        assertThat(simulator(false).beforeExecution(RTGS, random, delay)).isEmpty();
        verifyNoInteractions(random, delay);
        assertThat(output.getAll()).doesNotContain("simulated_network_failure");
    }

    @Test
    void selectsAndLogsConfiguredFailureAfterDelay(CapturedOutput output) throws InterruptedException {
        when(random.nextLong(10, 21)).thenReturn(20L);
        when(random.nextDouble()).thenReturn(0.49);
        when(random.nextInt(2)).thenReturn(1);

        var failure = simulator(true).beforeExecution(RTGS, random, delay).orElseThrow();

        verify(delay).sleep(20);
        assertThat(failure.type()).isEqualTo(TIMEOUT);
        assertThat(output.getAll()).contains(
                "simulated_network_failure engine=RTGS type=TIMEOUT occurredAt=" + failure.occurredAt());
    }

    @Test
    void drawAtThresholdDoesNotProduceFailure() throws InterruptedException {
        when(random.nextLong(10, 21)).thenReturn(10L);
        when(random.nextDouble()).thenReturn(0.5);

        assertThat(simulator(true).beforeExecution(RTGS, random, delay)).isEmpty();
        verify(delay).sleep(10);
    }

    @Test
    void achUsesDelayOnlyOverride() throws InterruptedException {
        assertThat(simulator(true).beforeExecution(ACH, random, delay)).isEmpty();
        verify(delay).sleep(30);
        verifyNoInteractions(random);
    }

    @Test
    void interruptedWaitIsNotReportedAsSimulatedFailure(CapturedOutput output) {
        assertThatThrownBy(() -> simulator(true).beforeExecution(ACH, random, milliseconds -> {
            throw new InterruptedException();
        })).isInstanceOf(InterruptedException.class);
        assertThat(output.getAll()).doesNotContain("simulated_network_failure");
    }

    private NetworkFaultSimulator simulator(boolean enabled) {
        return new NetworkFaultSimulator(new FaultSimulatorSettings(
                enabled, new Policy(0.5, 10, 20, List.of(CONNECTION_RESET, TIMEOUT)),
                new PolicyOverride(null, null, null, null),
                new PolicyOverride(0.0, 30L, 30L, List.of())));
    }
}
