package edu.softwarelab.starter.exception;

import org.springframework.http.HttpStatus;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * خطای استاندارد فراخوانی همسایه پس از اتمام تلاش‌ها (504 UPSTREAM_TIMEOUT یا 503 SERVICE_UNAVAILABLE).
 */
public class UpstreamException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public static final String CODE_UPSTREAM_TIMEOUT = "UPSTREAM_TIMEOUT";
    public static final String CODE_SERVICE_UNAVAILABLE = "SERVICE_UNAVAILABLE";

    private final HttpStatus status;
    private final String code;
    private final String destination;
    private final String correlationId;
    private final int attemptsUsed;

    public UpstreamException(
            HttpStatus status,
            String code,
            String detail,
            String destination,
            String correlationId,
            int attemptsUsed,
            Throwable cause) {
        super(detail, cause);
        this.status = status;
        this.code = code;
        this.destination = destination;
        this.correlationId = correlationId;
        this.attemptsUsed = attemptsUsed;
    }

    public static UpstreamException timeout(
            String destination,
            String correlationId,
            int attemptsUsed,
            String detail,
            Throwable cause) {
        return new UpstreamException(
                HttpStatus.GATEWAY_TIMEOUT,
                CODE_UPSTREAM_TIMEOUT,
                detail,
                destination,
                correlationId,
                attemptsUsed,
                cause);
    }

    public static UpstreamException unavailable(
            String destination,
            String correlationId,
            int attemptsUsed,
            String detail,
            Throwable cause) {
        return new UpstreamException(
                HttpStatus.SERVICE_UNAVAILABLE,
                CODE_SERVICE_UNAVAILABLE,
                detail,
                destination,
                correlationId,
                attemptsUsed,
                cause);
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getCode() {
        return code;
    }

    public String getDestination() {
        return destination;
    }

    public String getCorrelationId() {
        return correlationId;
    }

    public int getAttemptsUsed() {
        return attemptsUsed;
    }

    public Map<String, Object> toProblemBody(String fallbackCorrelationId) {
        String resolvedCorrelationId = (correlationId != null && !correlationId.isBlank())
                ? correlationId
                : (fallbackCorrelationId != null && !fallbackCorrelationId.isBlank()
                        ? fallbackCorrelationId
                        : UUID.randomUUID().toString());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", status == HttpStatus.GATEWAY_TIMEOUT
                ? "https://errors.labbank.example/upstream-timeout"
                : "https://errors.labbank.example/service-unavailable");
        body.put("title", status.getReasonPhrase());
        body.put("status", status.value());
        body.put("code", code);
        body.put("detail", getMessage());
        body.put("correlation_id", resolvedCorrelationId);
        return body;
    }
}
