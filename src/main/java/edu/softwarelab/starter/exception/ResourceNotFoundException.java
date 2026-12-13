package edu.softwarelab.starter.exception;

/**
 * خطای یافت نشدن منبع درخواست‌شده (404 NOT_FOUND).
 */
public class ResourceNotFoundException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String correlationId;

    public ResourceNotFoundException(String message, String correlationId) {
        super(message);
        this.correlationId = correlationId;
    }

    public String getCorrelationId() {
        return correlationId;
    }
}
