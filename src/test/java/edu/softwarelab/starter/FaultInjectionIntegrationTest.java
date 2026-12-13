package edu.softwarelab.starter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import edu.softwarelab.starter.client.S3WebhookClient;
import edu.softwarelab.starter.entity.SettlementTransfer;
import edu.softwarelab.starter.exception.UpstreamClientRejectedException;
import edu.softwarelab.starter.exception.UpstreamException;
import edu.softwarelab.starter.repository.SettlementTransferRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class FaultInjectionIntegrationTest extends PostgresIntegrationTest {

    private static final WireMockServer WIREMOCK = new WireMockServer(WireMockConfiguration.wireMockConfig().dynamicPort());
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .proxy(HttpClient.Builder.NO_PROXY)
            .build();

    static {
        WIREMOCK.start();
    }

    @DynamicPropertySource
    static void registerUpstreamUrls(DynamicPropertyRegistry registry) {
        String baseUrl = "http://localhost:" + WIREMOCK.port();
        registry.add("resilience.s3.base-url", () -> baseUrl);
        registry.add("resilience.s3.timeout-ms", () -> "500");
        registry.add("resilience.s3.connect-timeout-ms", () -> "250");
        registry.add("resilience.s3.retry-initial-delay-ms", () -> "80");
        registry.add("resilience.s3.retry-max-delay-ms", () -> "160");

        registry.add("resilience.ledger.enabled", () -> "true");
        registry.add("resilience.ledger.base-url", () -> baseUrl);
        registry.add("resilience.ledger.timeout-ms", () -> "500");
        registry.add("resilience.ledger.connect-timeout-ms", () -> "250");
        registry.add("resilience.ledger.retry-initial-delay-ms", () -> "80");
        registry.add("resilience.ledger.retry-max-delay-ms", () -> "160");
    }

    @AfterAll
    static void stopWireMock() {
        WIREMOCK.stop();
    }

    @LocalServerPort
    private int port;

    @Autowired
    private SettlementTransferRepository transferRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private S3WebhookClient s3WebhookClient;

    @BeforeEach
    void resetState() {
        WIREMOCK.resetAll();
        jdbcTemplate.execute("DELETE FROM outbox");
        jdbcTemplate.execute("DELETE FROM idempotency_keys");
        transferRepository.deleteAll();
    }

    private UUID createClearingInstruction(String iban, long amount) throws Exception {
        String body = """
                {
                  "destination_iban": "%s",
                  "amount": %d,
                  "currency": "IRR",
                  "settlement_type": "RTGS"
                }
                """.formatted(iban, amount);

        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/clearing-instructions"))
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", "fi-" + UUID.randomUUID())
                .header("X-Correlation-ID", "corr-fi-setup")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertThat(resp.statusCode()).isEqualTo(202);
        return UUID.fromString(JSON.readTree(resp.body()).path("instruction_id").asText());
    }

    @Test
    void slowUpstreamDelay3Seconds_returns504UpstreamTimeoutWithinDeadlineAndMax3Attempts() throws Exception {
        UUID instructionId = createClearingInstruction("IR430120000000000000000001", 2_500_000L);
        String corrId = "corr-timeout-" + UUID.randomUUID();
        String idemKey = "ledger-timeout-" + UUID.randomUUID();

        WIREMOCK.stubFor(post(urlEqualTo("/api/v1/entries"))
                .willReturn(aResponse()
                        .withFixedDelay(3000)
                        .withStatus(200)
                        .withBody("{\"status\":\"POSTED\"}")));

        long startedNanos = System.nanoTime();
        HttpRequest req = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + "/api/v1/clearing-instructions/" + instructionId + "/ledger-entries"))
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", idemKey)
                .header("X-Correlation-ID", corrId)
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        long elapsedMs = Duration.ofNanos(System.nanoTime() - startedNanos).toMillis();

        assertThat(elapsedMs).isLessThan(2800L);
        assertThat(resp.statusCode()).isEqualTo(504);
        assertThat(resp.headers().firstValue("Content-Type").orElse("")).startsWith("application/problem+json");

        JsonNode problem = JSON.readTree(resp.body());
        assertThat(problem.path("status").asInt()).isEqualTo(504);
        assertThat(problem.path("code").asText()).isEqualTo("UPSTREAM_TIMEOUT");
        assertThat(problem.path("correlation_id").asText()).isEqualTo(corrId);

        WIREMOCK.verify(3, postRequestedFor(urlEqualTo("/api/v1/entries"))
                .withHeader("Idempotency-Key", equalTo(idemKey))
                .withHeader("X-Correlation-ID", equalTo(corrId)));

        SettlementTransfer updated = transferRepository.findById(instructionId).orElseThrow();
        assertThat(updated.getLedgerStatus()).isEqualTo("UNKNOWN");
    }

    @Test
    void upstream503_returns503ServiceUnavailableWith3AttemptsAndSameIdempotencyKey() throws Exception {
        UUID instructionId = createClearingInstruction("IR430120000000000000000002", 1_500_000L);
        String corrId = "corr-503-" + UUID.randomUUID();
        String idemKey = "ledger-503-" + UUID.randomUUID();

        WIREMOCK.stubFor(post(urlEqualTo("/api/v1/entries"))
                .willReturn(serviceUnavailable().withBody("{\"error\":\"down\"}")));

        long startedNanos = System.nanoTime();
        HttpRequest req = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + "/api/v1/clearing-instructions/" + instructionId + "/ledger-entries"))
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", idemKey)
                .header("X-Correlation-ID", corrId)
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        long elapsedMs = Duration.ofNanos(System.nanoTime() - startedNanos).toMillis();

        assertThat(elapsedMs).isLessThan(2500L);
        assertThat(resp.statusCode()).isEqualTo(503);
        assertThat(resp.headers().firstValue("Content-Type").orElse("")).startsWith("application/problem+json");

        JsonNode problem = JSON.readTree(resp.body());
        assertThat(problem.path("status").asInt()).isEqualTo(503);
        assertThat(problem.path("code").asText()).isEqualTo("SERVICE_UNAVAILABLE");
        assertThat(problem.path("correlation_id").asText()).isEqualTo(corrId);

        List<LoggedRequest> requests = WIREMOCK.findAll(postRequestedFor(urlEqualTo("/api/v1/entries")));
        assertThat(requests).hasSize(3);
        Set<String> keys = requests.stream()
                .map(r -> r.getHeader("Idempotency-Key"))
                .collect(Collectors.toSet());
        assertThat(keys).containsExactly(idemKey);
    }

    @Test
    void s3WebhookClient_doesNotRetryNon429ClientErrors400() {
        UUID eventId = UUID.randomUUID();
        WIREMOCK.stubFor(post(urlEqualTo("/api/v1/settlement-callbacks"))
                .willReturn(badRequest().withBody("{\"code\":\"VALIDATION_ERROR\"}")));

        assertThatThrownBy(() -> s3WebhookClient.sendSettlementWebhook(
                eventId, "{\"event_id\":\"" + eventId + "\"}", "corr-400"))
                .isInstanceOf(UpstreamClientRejectedException.class);

        WIREMOCK.verify(1, postRequestedFor(urlEqualTo("/api/v1/settlement-callbacks"))
                .withHeader("X-LabBank-Event-Id", equalTo(eventId.toString())));
    }

    @Test
    void s3WebhookClient_3SecondDelayTimesOutBeforeDeadlineAndRetries3TimesWithSameEventId() {
        UUID eventId = UUID.randomUUID();
        WIREMOCK.stubFor(post(urlEqualTo("/api/v1/settlement-callbacks"))
                .willReturn(aResponse().withFixedDelay(3000).withStatus(200)));

        long startedNanos = System.nanoTime();
        assertThatThrownBy(() -> s3WebhookClient.sendSettlementWebhook(
                eventId, "{\"event_id\":\"" + eventId + "\"}", "corr-s3-delay"))
                .isInstanceOf(UpstreamException.class)
                .satisfies(ex -> assertThat(((UpstreamException) ex).getCode()).isEqualTo("UPSTREAM_TIMEOUT"));
        long elapsedMs = Duration.ofNanos(System.nanoTime() - startedNanos).toMillis();

        assertThat(elapsedMs).isLessThan(2800L);
        WIREMOCK.verify(3, postRequestedFor(urlEqualTo("/api/v1/settlement-callbacks"))
                .withHeader("X-LabBank-Event-Id", equalTo(eventId.toString()))
                .withHeader("X-Correlation-ID", equalTo("corr-s3-delay")));
    }
}
