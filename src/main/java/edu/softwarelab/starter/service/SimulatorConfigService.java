package edu.softwarelab.starter.service;

import edu.softwarelab.starter.dto.SimulatorConfigDto;
import edu.softwarelab.starter.exception.ValidationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.concurrent.atomic.AtomicReference;

/**
 * نگهداری و به‌روزرسانی امن پیکربندی شبیه‌ساز تسویه (PUT/GET /api/v1/simulator/config).
 */
@Service
public class SimulatorConfigService {

    private static final Logger log = LoggerFactory.getLogger(SimulatorConfigService.class);

    private final AtomicReference<SimulatorConfigDto> current;

    public SimulatorConfigService(
            @Value("${settlement.simulator.delay-ms:${settlement.rtgs.latency-ms:200}}") long initialDelayMs,
            @Value("${settlement.simulator.duplicate-webhooks:false}") boolean initialDuplicateWebhooks,
            @Value("${settlement.simulator.out-of-order:false}") boolean initialOutOfOrder,
            @Value("${settlement.simulator.transient-failure-rate:0.0}") double initialTransientRate,
            @Value("${settlement.simulator.failure-rate:0.0}") double initialFailureRate) {
        this.current = new AtomicReference<>(new SimulatorConfigDto(
                Math.max(0L, initialDelayMs),
                initialDuplicateWebhooks,
                initialOutOfOrder,
                clampRate(initialTransientRate),
                clampRate(initialFailureRate)));
    }

    public SimulatorConfigDto getConfig() {
        return current.get();
    }

    public SimulatorConfigDto updateConfig(SimulatorConfigDto request) {
        if (request == null) {
            throw new ValidationException("body", "Simulator configuration payload is required");
        }
        if (request.delayMs() != null && request.delayMs() < 0) {
            throw new ValidationException("delay_ms", "delay_ms must be >= 0");
        }
        if (request.transientFailureRate() != null
                && (request.transientFailureRate() < 0.0 || request.transientFailureRate() > 1.0)) {
            throw new ValidationException("transient_failure_rate", "transient_failure_rate must be between 0.0 and 1.0");
        }
        if (request.failureRate() != null
                && (request.failureRate() < 0.0 || request.failureRate() > 1.0)) {
            throw new ValidationException("failure_rate", "failure_rate must be between 0.0 and 1.0");
        }

        SimulatorConfigDto updated = current.updateAndGet(prev -> new SimulatorConfigDto(
                request.delayMs() != null ? request.delayMs() : prev.delayMs(),
                request.duplicateWebhooks() != null ? request.duplicateWebhooks() : prev.duplicateWebhooks(),
                request.outOfOrder() != null ? request.outOfOrder() : prev.outOfOrder(),
                request.transientFailureRate() != null ? request.transientFailureRate() : prev.transientFailureRate(),
                request.failureRate() != null ? request.failureRate() : prev.failureRate()));

        log.info("Updated S5 simulator config: delay_ms={}, duplicate_webhooks={}, out_of_order={}, transient_rate={}, failure_rate={}",
                updated.delayMs(), updated.duplicateWebhooks(), updated.outOfOrder(),
                updated.transientFailureRate(), updated.failureRate());
        return updated;
    }

    private static double clampRate(double rate) {
        return Math.max(0.0, Math.min(1.0, rate));
    }
}
