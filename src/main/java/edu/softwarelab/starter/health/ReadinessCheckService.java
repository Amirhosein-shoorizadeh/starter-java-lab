package edu.softwarelab.starter.health;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * سرویس تجمیع وضعیت آمادگی وابستگی‌های ضروری (دیتابیس و Kafka) و ثبت لاگ قابل پیگیری.
 */
@Service
public class ReadinessCheckService {

    private static final Logger log = LoggerFactory.getLogger(ReadinessCheckService.class);

    private final List<DependencyProbe> probes;

    public ReadinessCheckService(List<DependencyProbe> probes) {
        this.probes = List.copyOf(probes);
    }

    public ReadinessReport checkReadiness(String correlationId) {
        Map<String, DependencyHealth> results = new LinkedHashMap<>();
        boolean allUp = true;

        for (DependencyProbe probe : probes) {
            DependencyHealth health = probe.check();
            results.put(health.name(), health);
            if (!health.up()) {
                allUp = false;
            }
        }

        ReadinessReport report = new ReadinessReport(allUp, results);
        if (allUp) {
            log.info("Readiness check PASSED: correlation_id={}, dependencies={}",
                    correlationId, report.statusMap());
        } else {
            log.warn("Readiness check FAILED: correlation_id={}, dependencies={}, detail={}",
                    correlationId, report.statusMap(), report.failureSummary());
        }
        return report;
    }
}
