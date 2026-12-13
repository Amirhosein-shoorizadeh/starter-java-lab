package edu.softwarelab.starter.exception;

/**
 * خطای غیرگذرا از سمت سرویس مقصد (4xx غیر از 429) که هرگز نباید Retry شود.
 */
public class UpstreamClientRejectedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int statusCode;
    private final String destination;
    private final String correlationId;

    public UpstreamClientRejectedException(
            int statusCode,
            String destination,
            String correlationId,
            String message,
            Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
        this.destination = destination;
        this.correlationId = correlationId;
    }

    public int getStatusCode() {
        return statusCode;
    }

    public String getDestination() {
        return destination;
    }

    public String getCorrelationId() {
        return correlationId;
    }
}
