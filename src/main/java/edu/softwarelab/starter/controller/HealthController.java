package edu.softwarelab.starter.controller;

import edu.softwarelab.starter.health.ReadinessCheckService;
import edu.softwarelab.starter.health.ReadinessReport;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@CrossOrigin(origins = "*")
@RestController
public class HealthController {

    private static final Logger log = LoggerFactory.getLogger(HealthController.class);
    private static final MediaType PROBLEM_JSON = MediaType.parseMediaType("application/problem+json");

    private final ReadinessCheckService readinessCheckService;

    public HealthController(ReadinessCheckService readinessCheckService) {
        this.readinessCheckService = readinessCheckService;
    }

    /**
     * بررسی وضعیت اجرای پروسس (Liveness)
     */
    @GetMapping("/health")
    public ResponseEntity<Map<String, String>> health() {
        log.debug("Liveness probe GET /health -> status=UP");
        return ResponseEntity.ok(Map.of("status", "UP"));
    }

    /**
     * بررسی آمادگی سرویس و اتصال به وابستگی‌های ضروری (دیتابیس و Kafka) طبق الزامات GEN-06 و GEN-10
     */
    @GetMapping("/ready")
    public ResponseEntity<Map<String, Object>> ready(HttpServletRequest request) {
        String correlationId = resolveCorrelationId(request);
        ReadinessReport report = readinessCheckService.checkReadiness(correlationId);

        if (report.ready()) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("status", "UP");
            body.putAll(report.statusMap());
            return ResponseEntity.ok(body);
        }

        return buildUnavailableResponse(report, correlationId);
    }

    private static String resolveCorrelationId(HttpServletRequest request) {
        String correlationId = request != null ? request.getHeader("X-Correlation-ID") : null;
        if (correlationId == null || correlationId.isBlank()) {
            return UUID.randomUUID().toString();
        }
        return correlationId;
    }

    /**
     * ساخت ساختار استاندارد خطای RFC 9457 و application/problem+json
     */
    private ResponseEntity<Map<String, Object>> buildUnavailableResponse(
            ReadinessReport report,
            String correlationId) {
        Map<String, Object> errorBody = new LinkedHashMap<>();
        errorBody.put("type", "https://errors.labbank.example/service-unavailable");
        errorBody.put("title", "Service Unavailable");
        errorBody.put("status", HttpStatus.SERVICE_UNAVAILABLE.value());
        errorBody.put("code", "SERVICE_UNAVAILABLE");
        errorBody.put("detail", report.failureSummary());
        errorBody.put("dependencies", report.statusMap());
        errorBody.put("correlation_id", correlationId);

        return ResponseEntity
                .status(HttpStatus.SERVICE_UNAVAILABLE)
                .contentType(PROBLEM_JSON)
                .body(errorBody);
    }
}