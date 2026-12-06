package edu.softwarelab.starter.exception;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

@RestControllerAdvice
public class IdempotencyExceptionHandler {

    private static final MediaType PROBLEM_JSON = MediaType.parseMediaType("application/problem+json");

    @ExceptionHandler(IdempotencyConflictException.class)
    public ResponseEntity<Map<String, Object>> handleIdempotencyConflict(
            IdempotencyConflictException ex,
            HttpServletRequest request) {
        String headerCorrelationId = request != null ? request.getHeader("X-Correlation-ID") : null;
        return ResponseEntity
                .status(HttpStatus.CONFLICT)
                .contentType(PROBLEM_JSON)
                .body(ex.toProblemBody(headerCorrelationId));
    }
}
