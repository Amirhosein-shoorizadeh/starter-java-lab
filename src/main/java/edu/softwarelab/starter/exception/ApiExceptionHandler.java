package edu.softwarelab.starter.exception;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.sql.SQLException;

@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ApiExceptionHandler {

    @ExceptionHandler(ConflictException.class)
    public ResponseEntity<ProblemDetail> conflict(ConflictException exception) {
        return problem(HttpStatus.CONFLICT, "Conflict", exception.getMessage(), "CONFLICT");
    }

    @ExceptionHandler(ValidationException.class)
    public ResponseEntity<ProblemDetail> validation(ValidationException exception) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, exception.getMessage());
        body.setTitle("Validation failed");
        body.setProperty("code", "VALIDATION_FAILED");
        body.setProperty("field", exception.field());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(body);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemDetail> invalidRequest(MethodArgumentNotValidException exception) {
        String detail = exception.getBindingResult().getFieldErrors().stream()
                .findFirst().map(error -> error.getField() + ": " + error.getDefaultMessage())
                .orElse("Request validation failed");
        return problem(HttpStatus.BAD_REQUEST, "Validation failed", detail, "VALIDATION_FAILED");
    }

    @ExceptionHandler({MissingRequestHeaderException.class, HttpMessageNotReadableException.class})
    public ResponseEntity<ProblemDetail> unreadableRequest(Exception exception) {
        String detail = exception instanceof MissingRequestHeaderException missing
                ? "Required header is missing: " + missing.getHeaderName()
                : "Request body is not valid JSON";
        return problem(HttpStatus.BAD_REQUEST, "Invalid request", detail, "VALIDATION_FAILED");
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ProblemDetail> typeMismatch(MethodArgumentTypeMismatchException exception) {
        return problem(HttpStatus.BAD_REQUEST, "Invalid request",
                "Invalid value for parameter: " + exception.getName(), "VALIDATION_FAILED");
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ProblemDetail> notFound(NoResourceFoundException exception) {
        return problem(HttpStatus.NOT_FOUND, "Not Found", "Requested resource was not found.", "NOT_FOUND");
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<ProblemDetail> persistenceFailure(DataAccessException exception) {
        String sqlState = sqlState(exception);
        if ("23505".equals(sqlState) || "40001".equals(sqlState)
                || "40P01".equals(sqlState) || "55P03".equals(sqlState)) {
            return problem(HttpStatus.CONFLICT, "Conflict", "The database rejected a concurrent or duplicate request.", "CONFLICT");
        }
        if ("23514".equals(sqlState)) {
            return problem(HttpStatus.UNPROCESSABLE_ENTITY, "Invalid instruction", "A database business rule was not satisfied.", "VALIDATION_FAILED");
        }
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "Persistence error", "The request could not be stored.", "INTERNAL_ERROR");
    }

    private static ResponseEntity<ProblemDetail> problem(HttpStatus status, String title, String detail, String code) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
        body.setTitle(title);
        body.setProperty("code", code);
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(body);
    }

    private static String sqlState(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sqlException) return sqlException.getSQLState();
        }
        return null;
    }
}
