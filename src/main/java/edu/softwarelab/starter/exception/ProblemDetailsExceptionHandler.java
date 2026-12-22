package edu.softwarelab.starter.exception;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * نگاشت متمرکز خطاهای استاندارد پروژه به قالب RFC 9457 Problem Details (application/problem+json).
 * کنترلر OrderController هندلر محلی خودش را دارد و دست‌نخورده می‌ماند.
 */
@RestControllerAdvice
public class ProblemDetailsExceptionHandler {

    private static final MediaType PROBLEM_JSON = MediaType.parseMediaType("application/problem+json");

    @ExceptionHandler(UpstreamException.class)
    public ResponseEntity<Map<String, Object>> handleUpstreamException(
            UpstreamException ex,
            HttpServletRequest request) {
        String headerCorrelationId = resolveHeaderCorrelationId(request);
        return ResponseEntity
                .status(ex.getStatus())
                .contentType(PROBLEM_JSON)
                .body(ex.toProblemBody(headerCorrelationId));
    }

    @ExceptionHandler(ValidationException.class)
    public ResponseEntity<Map<String, Object>> handleValidationException(
            ValidationException ex,
            HttpServletRequest request) {
        Map<String, Object> body = baseProblem(
                "https://errors.labbank.example/validation-error",
                "Bad Request",
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                ex.getMessage(),
                resolveHeaderCorrelationId(request));
        if (ex.field() != null && !ex.field().isBlank()) {
            body.put("field", ex.field());
        }
        return ResponseEntity
                .status(HttpStatus.BAD_REQUEST)
                .contentType(PROBLEM_JSON)
                .body(body);
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<Map<String, Object>> handleMissingHeader(
            MissingRequestHeaderException ex,
            HttpServletRequest request) {
        Map<String, Object> body = baseProblem(
                "https://errors.labbank.example/validation-error",
                "Bad Request",
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "Required header '" + ex.getHeaderName() + "' is missing",
                resolveHeaderCorrelationId(request));
        body.put("field", ex.getHeaderName());
        return ResponseEntity
                .status(HttpStatus.BAD_REQUEST)
                .contentType(PROBLEM_JSON)
                .body(body);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, Object>> handleUnreadableJson(
            HttpMessageNotReadableException ex,
            HttpServletRequest request) {
        Map<String, Object> body = baseProblem(
                "https://errors.labbank.example/validation-error",
                "Bad Request",
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "Malformed JSON request body",
                resolveHeaderCorrelationId(request));
        return ResponseEntity
                .status(HttpStatus.BAD_REQUEST)
                .contentType(PROBLEM_JSON)
                .body(body);
    }

    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<Map<String, Object>> handleNotFound(
            ResourceNotFoundException ex,
            HttpServletRequest request) {
        String corr = ex.getCorrelationId() != null && !ex.getCorrelationId().isBlank()
                ? ex.getCorrelationId()
                : resolveHeaderCorrelationId(request);
        Map<String, Object> body = baseProblem(
                "https://errors.labbank.example/not-found",
                "Not Found",
                HttpStatus.NOT_FOUND,
                "NOT_FOUND",
                ex.getMessage(),
                corr);
        return ResponseEntity
                .status(HttpStatus.NOT_FOUND)
                .contentType(PROBLEM_JSON)
                .body(body);
    }

    private static Map<String, Object> baseProblem(
            String type,
            String title,
            HttpStatus status,
            String code,
            String detail,
            String correlationId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", type);
        body.put("title", title);
        body.put("status", status.value());
        body.put("code", code);
        body.put("detail", detail);
        body.put("correlation_id", correlationId);
        return body;
    }

    private static String resolveHeaderCorrelationId(HttpServletRequest request) {
        if (request != null) {
            String cid = request.getHeader("X-Correlation-ID");
            if (cid != null && !cid.isBlank()) {
                return cid;
            }
        }
        return UUID.randomUUID().toString();
    }
}
