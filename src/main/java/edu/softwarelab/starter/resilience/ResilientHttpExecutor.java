package edu.softwarelab.starter.resilience;

import edu.softwarelab.starter.exception.UpstreamClientRejectedException;
import edu.softwarelab.starter.exception.UpstreamException;
import edu.softwarelab.starter.resilience.UpstreamResilienceProperties.UpstreamConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * اجرای فراخوانی‌های HTTP بیرونی با Timeout صریح، Retry با Backoff نمایی و Jitter
 * فقط برای خطاهای گذرا (Timeout، خطای اتصال، 429، 502، 503، 504) و ثبت یک خط لاگ برای هر تلاش.
 */
@Component
public class ResilientHttpExecutor {

    private static final Logger log = LoggerFactory.getLogger(ResilientHttpExecutor.class);

    public record HttpExecutionResult(int statusCode, String body, int attemptsUsed) {}

    @FunctionalInterface
    public interface Sleeper {
        void sleepMillis(long millis) throws InterruptedException;
    }

    private final Sleeper sleeper;

    public ResilientHttpExecutor() {
        this(Thread::sleep);
    }

    ResilientHttpExecutor(Sleeper sleeper) {
        this.sleeper = sleeper;
    }

    /**
     * ارسال POST با بدنه JSON به مقصد با حفظ سرآیندهای ثابت (مثل Idempotency-Key و X-LabBank-Event-Id)
     * در تمام تلاش‌ها.
     */
    public HttpExecutionResult postJson(
            String destination,
            UpstreamConfig config,
            String pathOverride,
            String jsonBody,
            Map<String, String> headers,
            String correlationId) {

        String baseUrl = normalizeBaseUrl(config.getBaseUrl());
        String path = normalizePath(pathOverride != null ? pathOverride : config.getPath());
        String targetUrl = baseUrl + path;
        int maxAttempts = Math.max(1, config.getMaxAttempts());
        long initialDelayMs = Math.max(0L, config.getRetryInitialDelayMs());
        long maxDelayMs = Math.max(initialDelayMs, config.getRetryMaxDelayMs());

        RestClient client = buildClient(baseUrl, config.getConnectTimeoutMs(), config.getTimeoutMs());

        Throwable lastCause = null;
        boolean lastWasTimeout = false;
        String lastDetail = "Upstream call failed";

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                ResponseEntity<String> response = client.post()
                        .uri(path)
                        .contentType(MediaType.APPLICATION_JSON)
                        .headers(httpHeaders -> applyHeaders(httpHeaders, headers, correlationId))
                        .body(jsonBody)
                        .retrieve()
                        .toEntity(String.class);

                int status = response.getStatusCode().value();
                log.info("Outbound HTTP attempt: destination={}, url={}, attempt={}/{}, result=HTTP_{}, X-Correlation-ID={}",
                        destination, targetUrl, attempt, maxAttempts, status, correlationId);
                return new HttpExecutionResult(status, response.getBody(), attempt);

            } catch (HttpStatusCodeException ex) {
                int status = ex.getStatusCode().value();
                lastCause = ex;
                lastWasTimeout = (status == 504);
                lastDetail = destination + " returned HTTP " + status;

                if (isTransientStatus(status)) {
                    log.warn("Outbound HTTP attempt: destination={}, url={}, attempt={}/{}, result=TRANSIENT_HTTP_{}, X-Correlation-ID={}",
                            destination, targetUrl, attempt, maxAttempts, status, correlationId);
                    if (attempt < maxAttempts) {
                        waitWithExponentialJitter(attempt, initialDelayMs, maxDelayMs, destination, correlationId);
                        continue;
                    }
                    break;
                }

                if (status >= 400 && status < 500) {
                    log.warn("Outbound HTTP attempt: destination={}, url={}, attempt={}/{}, result=NON_RETRYABLE_HTTP_{}, X-Correlation-ID={}",
                            destination, targetUrl, attempt, maxAttempts, status, correlationId);
                    throw new UpstreamClientRejectedException(
                            status,
                            destination,
                            correlationId,
                            destination + " rejected request with HTTP " + status,
                            ex);
                }

                log.error("Outbound HTTP attempt: destination={}, url={}, attempt={}/{}, result=NON_RETRYABLE_HTTP_{}, X-Correlation-ID={}",
                        destination, targetUrl, attempt, maxAttempts, status, correlationId);
                throw UpstreamException.unavailable(destination, correlationId, attempt, lastDetail, ex);

            } catch (RestClientException ex) {
                lastCause = ex;
                lastWasTimeout = isTimeoutException(ex);
                String resultLabel = lastWasTimeout ? "TIMEOUT" : "CONNECTION_ERROR";
                lastDetail = destination + (lastWasTimeout ? " timed out" : " connection failed: " + ex.getMessage());

                log.warn("Outbound HTTP attempt: destination={}, url={}, attempt={}/{}, result={}, X-Correlation-ID={}",
                        destination, targetUrl, attempt, maxAttempts, resultLabel, correlationId);

                if (attempt < maxAttempts) {
                    waitWithExponentialJitter(attempt, initialDelayMs, maxDelayMs, destination, correlationId);
                    continue;
                }
                break;
            }
        }

        if (lastWasTimeout) {
            throw UpstreamException.timeout(destination, correlationId, maxAttempts, lastDetail, lastCause);
        }
        throw UpstreamException.unavailable(destination, correlationId, maxAttempts, lastDetail, lastCause);
    }

    private RestClient buildClient(String baseUrl, long connectTimeoutMs, long readTimeoutMs) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(Math.max(50L, connectTimeoutMs)));
        factory.setReadTimeout(Duration.ofMillis(Math.max(50L, readTimeoutMs)));
        return RestClient.builder()
                .requestFactory(factory)
                .baseUrl(baseUrl)
                .build();
    }

    private void waitWithExponentialJitter(
            int attempt,
            long initialDelayMs,
            long maxDelayMs,
            String destination,
            String correlationId) {
        if (initialDelayMs <= 0 || maxDelayMs <= 0) {
            return;
        }
        long multiplier = 1L << Math.min(10, attempt - 1);
        long capMs = Math.min(maxDelayMs, initialDelayMs * multiplier);
        long minMs = Math.max(1L, capMs / 4);
        long waitMs = capMs <= minMs ? capMs : ThreadLocalRandom.current().nextLong(minMs, capMs + 1);
        try {
            sleeper.sleepMillis(waitMs);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw UpstreamException.unavailable(
                    destination,
                    correlationId,
                    attempt,
                    "Interrupted during retry backoff for " + destination,
                    ie);
        }
    }

    private static void applyHeaders(HttpHeaders httpHeaders, Map<String, String> headers, String correlationId) {
        if (headers != null) {
            headers.forEach((k, v) -> {
                if (k != null && v != null && !v.isBlank()) {
                    httpHeaders.set(k, v);
                }
            });
        }
        if (correlationId != null && !correlationId.isBlank()) {
            httpHeaders.set("X-Correlation-ID", correlationId);
        }
    }

    private static boolean isTransientStatus(int status) {
        return status == 429 || status == 502 || status == 503 || status == 504;
    }

    private static boolean isTimeoutException(Throwable ex) {
        Throwable cur = ex;
        while (cur != null) {
            if (cur instanceof SocketTimeoutException || cur instanceof HttpTimeoutException) {
                return true;
            }
            String msg = cur.getMessage();
            if (msg != null) {
                String lower = msg.toLowerCase(Locale.ROOT);
                if (lower.contains("timed out") || lower.contains("timeout")) {
                    return true;
                }
            }
            cur = cur.getCause();
        }
        return false;
    }

    private static String normalizeBaseUrl(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalStateException("Upstream base URL must be configured");
        }
        return baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    private static String normalizePath(String path) {
        if (path == null || path.isBlank()) {
            return "";
        }
        return path.startsWith("/") ? path : "/" + path;
    }
}
