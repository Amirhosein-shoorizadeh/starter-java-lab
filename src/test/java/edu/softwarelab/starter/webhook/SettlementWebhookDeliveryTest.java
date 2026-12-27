package edu.softwarelab.starter.webhook;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import edu.softwarelab.starter.PostgresIntegrationTest;
import edu.softwarelab.starter.scheduler.SettlementWebhookPublisher;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class SettlementWebhookDeliveryTest extends PostgresIntegrationTest {

    private static final byte[] KEY = UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8);

    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;

    @Test
    void retryKeepsEventIdAndBodyAndSignsEveryAttempt() throws Exception {
        UUID transferId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        String payload = "{\"message_id\":\"" + eventId + "\",\"correlation_id\":\"" + transferId + "\"}";
        jdbc.update("DELETE FROM settlement_result_outbox");
        jdbc.update("""
                INSERT INTO settlement_transfers
                    (id, idempotency_key, correlation_id, destination_iban, amount, currency, settlement_type, status)
                VALUES (?, ?, ?, 'IR430120000000000000000001', 1000, 'IRR', 'RTGS', 'SETTLED')
                """, transferId, "wh-" + transferId, transferId.toString());
        jdbc.update("INSERT INTO settlement_result_outbox (id, transfer_id, payload) VALUES (?, ?, ?)",
                eventId, transferId, payload);

        List<String> eventIds = new ArrayList<>();
        List<byte[]> bodies = new ArrayList<>();
        List<WebhookSignature.Result> signatures = new ArrayList<>();
        AtomicInteger calls = new AtomicInteger();
        HttpServer s3 = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s3.createContext("/hook", exchange -> {
            byte[] body = exchange.getRequestBody().readAllBytes();
            eventIds.add(exchange.getRequestHeaders().getFirst("X-LabBank-Event-Id"));
            bodies.add(body);
            signatures.add(WebhookSignature.verify(
                    exchange.getRequestHeaders().getFirst("X-LabBank-Signature"), body, Instant.now(), KEY));
            exchange.sendResponseHeaders(calls.incrementAndGet() == 1 ? 503 : 200, -1);
            exchange.close();
        });
        s3.start();
        try {
            SettlementWebhookPublisher publisher = new SettlementWebhookPublisher(jdbc, mapper,
                    "http://127.0.0.1:" + s3.getAddress().getPort() + "/hook",
                    new String(KEY, StandardCharsets.UTF_8), 10);
            publisher.publishPending();
            jdbc.update("UPDATE settlement_result_outbox SET webhook_next_attempt_at = now() WHERE id = ?", eventId);
            publisher.publishPending();
        } finally {
            s3.stop(0);
        }

        assertThat(eventIds).containsExactly(eventId.toString(), eventId.toString());
        assertThat(bodies.get(0)).isEqualTo(bodies.get(1));
        assertThat(signatures).containsOnly(WebhookSignature.Result.OK);
        assertThat(jdbc.queryForObject("SELECT webhook_status FROM settlement_result_outbox WHERE id = ?",
                String.class, eventId)).isEqualTo("DELIVERED");
    }
}
