package edu.softwarelab.starter.health;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * نتیجه‌ی تجمیع‌شده‌ی بررسی آمادگی وابستگی‌های سرویس.
 */
public record ReadinessReport(boolean ready, Map<String, DependencyHealth> dependencies) {

    public ReadinessReport {
        dependencies = Collections.unmodifiableMap(new LinkedHashMap<>(dependencies));
    }

    public Map<String, String> statusMap() {
        Map<String, String> statuses = new LinkedHashMap<>();
        dependencies.forEach((name, health) -> statuses.put(name, health.statusText()));
        return Collections.unmodifiableMap(statuses);
    }

    public String failureSummary() {
        return dependencies.values().stream()
                .filter(dep -> !dep.up())
                .map(dep -> dep.name() + ": " + dep.detail())
                .collect(Collectors.joining("; "));
    }
}
