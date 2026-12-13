package edu.softwarelab.starter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import edu.softwarelab.starter.dto.SimulatorConfigDto;
import edu.softwarelab.starter.entity.SettlementStatus;
import edu.softwarelab.starter.entity.SettlementTransfer;
import edu.softwarelab.starter.repository.SettlementTransferRepository;
import edu.softwarelab.starter.service.ClearingSettlementProcessor;
import edu.softwarelab.starter.service.SettlementProcessingService.ProcessingOutcome;
import edu.softwarelab.starter.service.SettlementRecoveryScheduler;
import edu.softwarelab.starter.service.SimulatorConfigService;
import edu.softwarelab.starter.service.WebhookOutboxRelay;
import edu.softwarelab.starter.service.WebhookOutboxService;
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

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class WebhookOutboxIntegrationTest extends PostgresIntegrationTest {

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
    static void configureS3Stub(DynamicPropertyRegistry registry) {
        registry.add("resilience.s3.base-url", () -> "http://localhost:" + WIREMOCK.port());
        registry.add("resilience.s3.timeout-ms", () -> "500");
        registry.add("resilience.s3.connect-timeout-ms", () -> "250");
        registry.add("resilience.s3.retry-initial-delay-ms", () -> "60");
        registry.add("resilience.s3.retry-max-delay-ms", () -> "120");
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
    private ClearingSettlementProcessor clearingProcessor;

    @Autowired
    private WebhookOutboxRelay outboxRelay;

    @Autowired
    private WebhookOutboxService outboxService;

    @Autowired
    private SimulatorConfigService simulatorConfigService;

    @Autowired
    private SettlementRecoveryScheduler recoveryScheduler;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void resetAll() {
        WIREMOCK.resetAll();
        jdbcTemplate.execute("DELETE FROM outbox");
        jdbcTemplate.execute("DELETE FROM idempotency_keys");
        transferRepository.deleteAll();
        simulatorConfigService.updateConfig(new SimulatorConfigDto(0L, false, false, 0.0, 0.0));
    }

    private SettlementTransfer insertAcceptedClearingTransfer(String destIban, long amount, String corrId) {
        SettlementTransfer t = new SettlementTransfer();
        UUID id = UUID.randomUUID();
        t.setId(id);
        t.setIdempotencyKey("idem-" + id);
        t.setCorrelationId(corrId);
        t.setDestinationIban(destIban);
        t.setAmount(amount);
        t.setCurrency("IRR");
        t.setSettlementType("RTGS");
        t.setStatus(SettlementStatus.ACCEPTED);
        t.setExternalReference("STL-" + id.toString().substring(0, 8).toUpperCase());
        return transferRepository.saveAndFlush(t);
    }

    @Test
    void receiverReturns503TwiceThen200_threeAttemptsWithIdenticalEventIdAndPublishedAfter200() throws Exception {
        SettlementTransfer t = insertAcceptedClearingTransfer("IR430120000000000000000001", 2_500_000L, "corr-s5-retry");
        ProcessingOutcome outcome = clearingProcessor.processInstruction(t.getId());
        assertThat(outcome).isEqualTo(ProcessingOutcome.SETTLED);
        assertThat(outboxService.countUnpublished()).isEqualTo(1);

        WIREMOCK.stubFor(post(urlEqualTo("/api/v1/settlement-callbacks"))
                .inScenario("S3-Retry-2x503-Then-200")
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(serviceUnavailable())
                .willSetStateTo("ATTEMPT_2"));
        WIREMOCK.stubFor(post(urlEqualTo("/api/v1/settlement-callbacks"))
                .inScenario("S3-Retry-2x503-Then-200")
                .whenScenarioStateIs("ATTEMPT_2")
                .willReturn(serviceUnavailable())
                .willSetStateTo("ATTEMPT_3"));
        WIREMOCK.stubFor(post(urlEqualTo("/api/v1/settlement-callbacks"))
                .inScenario("S3-Retry-2x503-Then-200")
                .whenScenarioStateIs("ATTEMPT_3")
                .willReturn(okJson("{\"status\":\"received\"}")));

        int delivered = outboxRelay.pollAndDeliver();
        assertThat(delivered).isEqualTo(1);
        assertThat(outboxService.countUnpublished()).isZero();

        List<LoggedRequest> requests = WIREMOCK.findAll(postRequestedFor(urlEqualTo("/api/v1/settlement-callbacks")));
        assertThat(requests).hasSize(3);

        Set<String> eventIds = requests.stream()
                .map(r -> r.getHeader("X-LabBank-Event-Id"))
                .collect(Collectors.toSet());
        assertThat(eventIds).hasSize(1);
        assertThat(requests).allSatisfy(r ->
                assertThat(r.getHeader("X-Correlation-ID")).isEqualTo("corr-s5-retry"));

        JsonNode payload = JSON.readTree(requests.get(0).getBodyAsString());
        assertThat(payload.path("event_type").asText()).isEqualTo("ClearingSettled");
        assertThat(payload.path("producer").asText()).isEqualTo("settlement");
        assertThat(payload.path("event_id").asText()).isEqualTo(eventIds.iterator().next());
        assertThat(payload.path("data").path("status").asText()).isEqualTo("SETTLED");
    }

    @Test
    void ibanEndingWith0000_isRejectedPerStlBr01AndQueuesClearingRejectedOutbox() throws Exception {
        SettlementTransfer t = insertAcceptedClearingTransfer("IR430120000000000000000000", 1_000_000L, "corr-br01");
        ProcessingOutcome outcome = clearingProcessor.processInstruction(t.getId());

        assertThat(outcome).isEqualTo(ProcessingOutcome.FAILED);
        SettlementTransfer saved = transferRepository.findById(t.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(SettlementStatus.FAILED);
        assertThat(saved.getFailureCode()).isEqualTo("DESTINATION_BANK_REJECTED");

        String payloadJson = jdbcTemplate.queryForObject(
                "SELECT payload::text FROM outbox WHERE payload->>'aggregate_id' = ?",
                String.class, t.getId().toString());
        JsonNode envelope = JSON.readTree(payloadJson);
        assertThat(envelope.path("event_type").asText()).isEqualTo("ClearingRejected");
        assertThat(envelope.path("data").path("status").asText()).isEqualTo("FAILED");
        assertThat(envelope.path("data").path("failure_code").asText()).isEqualTo("DESTINATION_BANK_REJECTED");
    }

    @Test
    void whenS3IsDown_outboxRemainsUnpublishedUntilS3Recovers() {
        SettlementTransfer t = insertAcceptedClearingTransfer("IR430120000000000000000002", 500_000L, "corr-down-recover");
        clearingProcessor.processInstruction(t.getId());

        WIREMOCK.stubFor(post(urlEqualTo("/api/v1/settlement-callbacks"))
                .willReturn(serviceUnavailable()));

        int firstCycle = outboxRelay.pollAndDeliver();
        assertThat(firstCycle).isZero();
        assertThat(outboxService.countUnpublished()).isEqualTo(1);

        // Simulate backoff elapsed and S3 coming back online
        jdbcTemplate.update("UPDATE outbox SET next_attempt_at = now() - interval '1 second'");
        WIREMOCK.resetAll();
        WIREMOCK.stubFor(post(urlEqualTo("/api/v1/settlement-callbacks"))
                .willReturn(okJson("{\"status\":\"received\"}")));

        int secondCycle = outboxRelay.pollAndDeliver();
        assertThat(secondCycle).isEqualTo(1);
        assertThat(outboxService.countUnpublished()).isZero();
    }

    @Test
    void simulatorConfigApi_supportsDelayDuplicateAndOutOfOrderWithoutBlockingSubmission() throws Exception {
        String configBody = """
                {
                  "delay_ms": 1500,
                  "duplicate_webhooks": true,
                  "out_of_order": true
                }
                """;
        HttpRequest putCfg = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/simulator/config"))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(configBody, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> cfgResp = HTTP.send(putCfg, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertThat(cfgResp.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(cfgResp.body()).path("delay_ms").asLong()).isEqualTo(1500L);

        long startNs = System.nanoTime();
        String instructionBody = """
                {
                  "destination_iban": "IR430120000000000000000001",
                  "amount": 750000,
                  "currency": "IRR",
                  "settlement_type": "RTGS"
                }
                """;
        HttpRequest postReq = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/clearing-instructions"))
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", "sim-" + UUID.randomUUID())
                .POST(HttpRequest.BodyPublishers.ofString(instructionBody, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> postResp = HTTP.send(postReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        long submitMs = Duration.ofNanos(System.nanoTime() - startNs).toMillis();

        assertThat(postResp.statusCode()).isEqualTo(202);
        assertThat(submitMs).isLessThan(1000L);

        UUID txId = UUID.fromString(JSON.readTree(postResp.body()).path("instruction_id").asText());
        long deadline = System.currentTimeMillis() + 5000L;
        while (outboxService.countByAggregateId(txId) < 2 && System.currentTimeMillis() < deadline) {
            Thread.sleep(100);
        }
        assertThat(outboxService.countByAggregateId(txId)).isEqualTo(2);

        WIREMOCK.stubFor(post(urlEqualTo("/api/v1/settlement-callbacks"))
                .willReturn(okJson("{\"status\":\"received\"}")));

        jdbcTemplate.update("UPDATE outbox SET next_attempt_at = now() - interval '1 second'");
        int delivered = outboxRelay.pollAndDeliver();
        assertThat(delivered).isEqualTo(2);

        // 2 outbox rows * 2 duplicate deliveries each = 4 HTTP calls
        WIREMOCK.verify(4, postRequestedFor(urlEqualTo("/api/v1/settlement-callbacks")));
    }

    @Test
    void crashRecovery_recoversInFlightProcessingTransferAndQueuesWebhook() {
        SettlementTransfer stuck = insertAcceptedClearingTransfer("IR430120000000000000000003", 900_000L, "corr-crash-rec");
        stuck.setStatus(SettlementStatus.PROCESSING);
        transferRepository.saveAndFlush(stuck);

        int reprocessed = recoveryScheduler.recoverStuckImmediateAndReprocess();

        assertThat(reprocessed).isEqualTo(1);
        SettlementTransfer recovered = transferRepository.findById(stuck.getId()).orElseThrow();
        assertThat(recovered.getStatus()).isEqualTo(SettlementStatus.SETTLED);
        assertThat(outboxService.countByAggregateId(stuck.getId())).isEqualTo(1);
    }
}
