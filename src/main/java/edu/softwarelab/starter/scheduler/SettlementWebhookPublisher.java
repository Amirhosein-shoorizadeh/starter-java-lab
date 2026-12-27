package edu.softwarelab.starter.scheduler;

import com.fasterxml.jackson.databind.ObjectMapper;
import edu.softwarelab.starter.webhook.WebhookSignature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * نتیجه‌ی تسویه را طبق webhook/contract.md به S3 می‌فرستد.
 * تلاش دوباره همان Event-Id و همان بایت‌های بدنه را دارد، با t و امضای تازه.
 * اگر آدرس یا کلید تنظیم نشده باشد، ردیف‌ها PENDING می‌مانند.
 */
@Component
public class SettlementWebhookPublisher {

    private static final Logger log = LoggerFactory.getLogger(SettlementWebhookPublisher.class);
    private static final int MAX_ATTEMPTS = 20;

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final String url;
    private final byte[] secret;
    private final int batchSize;
    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(3))
            .build();

    public SettlementWebhookPublisher(JdbcTemplate jdbc,
                                      ObjectMapper mapper,
                                      @Value("${settlement.webhook.url:}") String url,
                                      @Value("${settlement.webhook.secret:}") String secret,
                                      @Value("${settlement.webhook.batch-size:10}") int batchSize) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.url = url;
        this.secret = secret.isBlank() ? null : secret.getBytes(StandardCharsets.UTF_8);
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${settlement.webhook.poll-ms:2000}")
    public void publishPending() {
        if (url.isBlank() || secret == null) return;
        // یک UPDATE اتمیک: ردیف برداشته‌شده تا ۲ دقیقه بعد دوباره برداشته نمی‌شود (حتی اگر نمونه بمیرد)
        List<Delivery> batch = jdbc.query("""
                WITH picked AS (
                    SELECT id FROM settlement_result_outbox
                    WHERE webhook_status = 'PENDING' AND webhook_next_attempt_at <= now()
                    ORDER BY webhook_next_attempt_at, id
                    LIMIT ? FOR UPDATE SKIP LOCKED
                )
                UPDATE settlement_result_outbox AS outbox
                   SET webhook_attempt_count = outbox.webhook_attempt_count + 1,
                       webhook_next_attempt_at = now() + interval '2 minutes'
                  FROM picked
                 WHERE outbox.id = picked.id
                RETURNING outbox.id, outbox.payload, outbox.webhook_attempt_count
                """, (rs, n) -> new Delivery(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3)), batchSize);
        batch.forEach(this::deliver);
    }

    private void deliver(Delivery delivery) {
        try {
            byte[] body = delivery.payload().getBytes(StandardCharsets.UTF_8);
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "application/json")
                    .header("X-LabBank-Event-Id", delivery.id().toString())
                    .header("X-LabBank-Signature", WebhookSignature.sign(secret, body, Instant.now()))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body));
            String correlationId = mapper.readTree(body).path("correlation_id").asText("");
            if (!correlationId.isBlank()) request.header("X-Correlation-ID", correlationId);

            int status = http.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
            if (status == 200) {
                jdbc.update("""
                        UPDATE settlement_result_outbox
                           SET webhook_status = 'DELIVERED', webhook_delivered_at = now(), webhook_last_error = NULL
                         WHERE id = ?
                        """, delivery.id());
                return;
            }
            failed(delivery, "HTTP " + status);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            failed(delivery, e.getClass().getSimpleName());
        }
    }

    private void failed(Delivery delivery, String reason) {
        boolean giveUp = delivery.attempt() >= MAX_ATTEMPTS;
        long delaySeconds = Math.min(600, 5L << Math.min(delivery.attempt() - 1, 7));
        jdbc.update("""
                UPDATE settlement_result_outbox
                   SET webhook_status = ?, webhook_last_error = ?,
                       webhook_next_attempt_at = now() + make_interval(secs => ?)
                 WHERE id = ?
                """, giveUp ? "FAILED" : "PENDING", reason, (double) delaySeconds, delivery.id());
        log.warn("Webhook delivery failed: event_id={} attempt={} reason={} give_up={}",
                delivery.id(), delivery.attempt(), reason, giveUp);
    }

    private record Delivery(UUID id, String payload, int attempt) { }
}
