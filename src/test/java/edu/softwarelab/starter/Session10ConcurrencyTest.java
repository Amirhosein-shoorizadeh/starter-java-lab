package edu.softwarelab.starter;

import edu.softwarelab.starter.engine.RtgsSettlementEngine;
import edu.softwarelab.starter.engine.SettlementDecision;
import edu.softwarelab.starter.service.SettlementProcessingService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.boot.test.mock.mockito.MockBean;

import java.util.*;
import java.util.concurrent.*;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
        "settlement.worker.enabled=false",
        "security.keys.s3-clearing=test-only-s3",
        "settlement.outbox.publisher-enabled=false",
        "spring.datasource.hikari.maximum-pool-size=30"
})
class Session10ConcurrencyTest extends PostgresIntegrationTest {

    @DynamicPropertySource
    static void isolateConcurrencySchema(DynamicPropertyRegistry registry) {
        String schema = "s10_" + UUID.randomUUID().toString().replace("-", "");
        registry.add("spring.datasource.hikari.schema", () -> schema);
        registry.add("spring.flyway.default-schema", () -> schema);
        registry.add("spring.jpa.properties.hibernate.default_schema", () -> schema);
    }

    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;
    @Autowired SettlementProcessingService processing;
    @LocalServerPort int port;
    @MockBean RtgsSettlementEngine engine;

    @AfterEach
    void cleanOnlySession10Rows() {
        jdbc.update("DELETE FROM settlement_result_outbox WHERE transfer_id IN (SELECT id FROM settlement_transfers WHERE idempotency_key LIKE 's10-test-%')");
        jdbc.update("DELETE FROM settlement_transfers WHERE idempotency_key LIKE 's10-test-%'");
        reset(engine);
    }

    @Test
    void differentPayloadForExistingTransferReturnsConflict() {
        UUID transferId = UUID.randomUUID();
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth("test-only-s3");
        headers.set("Idempotency-Key", "s10-test-original-" + transferId);
        Map<String, Object> body = new HashMap<>(Map.of("transfer_id", transferId.toString(),
                "dest_iban", "IR860120000000000000000003", "amount", 1000, "currency", "IRR"));
        String url = "http://localhost:" + port + "/api/v1/clearing-instructions";
        assertThat(http.postForEntity(url, new HttpEntity<>(body, headers), Map.class).getStatusCode())
                .isEqualTo(HttpStatus.ACCEPTED);
        headers.set("Idempotency-Key", "s10-test-conflict-" + transferId);
        body.put("amount", 2000);
        ResponseEntity<Map> conflict = http.postForEntity(url, new HttpEntity<>(body, headers), Map.class);
        assertThat(conflict.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(conflict.getBody().get("detail")).isEqualTo("این شناسهٔ دستور قبلاً با اطلاعات متفاوت ثبت شده است.");
        assertThat(jdbc.queryForObject("SELECT amount FROM settlement_transfers WHERE id = ?", Long.class, transferId))
                .isEqualTo(1000L);
    }

    @Test
    void malformedIbanIsRejectedBeforeAnInstructionIsStored() {
        UUID transferId = UUID.randomUUID();
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth("test-only-s3");
        headers.set("Idempotency-Key", "s10-test-invalid-" + transferId);
        Map<String, Object> body = Map.of("transfer_id", transferId.toString(), "dest_iban", "1111565656", "amount", 1000, "currency", "IRR");

        ResponseEntity<Map> response = http.exchange("http://localhost:" + port + "/api/v1/clearing-instructions",
                HttpMethod.POST, new HttpEntity<>(body, headers), Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().get("detail")).isEqualTo("شماره شبای مقصد باید با IR شروع شود و پس از آن ۲۴ رقم داشته باشد.");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM settlement_transfers WHERE id = ?", Integer.class, transferId)).isZero();
    }

    @Test
    void preservesIncomingCorrelationIdOnClearingInstructionAndOutbox() {
        when(engine.supports("RTGS")).thenReturn(true);
        when(engine.decide(any())).thenReturn(SettlementDecision.settled());

        UUID transferId = UUID.randomUUID();
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth("test-only-s3");
        headers.set("Idempotency-Key", "s10-test-corr-" + transferId);
        headers.set("X-Correlation-ID", "corr-from-s3-123");
        Map<String, Object> body = Map.of(
                "transfer_id", transferId.toString(),
                "dest_iban", "IR860120000000000000000003",
                "amount", 1000,
                "currency", "IRR");

        ResponseEntity<Map> response = http.postForEntity(
                "http://localhost:" + port + "/api/v1/clearing-instructions",
                new HttpEntity<>(body, headers),
                Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        String storedCorrelationId = jdbc.queryForObject(
                "SELECT correlation_id FROM settlement_transfers WHERE id = ?",
                String.class, transferId);
        assertThat(storedCorrelationId).isEqualTo("corr-from-s3-123");

        assertThat(processing.process(transferId))
                .isEqualTo(edu.softwarelab.starter.service.SettlementProcessingService.ProcessingOutcome.SETTLED);
        String outboxPayload = jdbc.queryForObject(
                "SELECT payload FROM settlement_result_outbox WHERE transfer_id = ?",
                String.class, transferId);
        assertThat(outboxPayload).contains("\"correlation_id\":\"corr-from-s3-123\"");
    }

    @Test
    void oversizedCorrelationIdIsRejectedWithoutStoring() {
        UUID transferId = UUID.randomUUID();
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth("test-only-s3");
        headers.set("Idempotency-Key", "s10-test-corr-bad-" + transferId);
        headers.set("X-Correlation-ID", "c".repeat(101));
        Map<String, Object> body = Map.of(
                "transfer_id", transferId.toString(),
                "dest_iban", "IR860120000000000000000003",
                "amount", 1000,
                "currency", "IRR");

        ResponseEntity<Map> response = http.postForEntity(
                "http://localhost:" + port + "/api/v1/clearing-instructions",
                new HttpEntity<>(body, headers),
                Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM settlement_transfers WHERE id = ?", Integer.class, transferId))
                .isZero();
    }

    @RepeatedTest(10)
    void concurrentDifferentKeysForSameTransferReturnOneInstruction() throws Exception {
        UUID transferId = UUID.randomUUID();
        CyclicBarrier barrier = new CyclicBarrier(10);
        ExecutorService pool = Executors.newFixedThreadPool(10);
        try {
            List<Future<ResponseEntity<Map>>> results = IntStream.range(0, 10).mapToObj(i -> pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                HttpHeaders headers = new HttpHeaders();
                headers.setContentType(MediaType.APPLICATION_JSON);
                headers.setBearerAuth("test-only-s3");
                headers.set("Idempotency-Key", "s10-test-http-" + UUID.randomUUID());
                Map<String, Object> body = Map.of("transfer_id", transferId.toString(), "dest_iban", "IR860120000000000000000003", "amount", 1000, "currency", "IRR");
                return http.exchange("http://localhost:" + port + "/api/v1/clearing-instructions", HttpMethod.POST,
                        new HttpEntity<>(body, headers), Map.class);
            })).toList();
            List<ResponseEntity<Map>> responses = new ArrayList<>();
            for (Future<ResponseEntity<Map>> future : results) responses.add(future.get(30, TimeUnit.SECONDS));
            assertThat(responses).allSatisfy(response -> assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED));
            assertThat(responses)
                    .extracting(response -> response.getBody().get("instruction_id"))
                    .containsOnly(transferId.toString());
            assertThat(jdbc.queryForObject("SELECT count(*) FROM settlement_transfers WHERE id = ?", Integer.class, transferId)).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @RepeatedTest(10)
    void concurrentSameKeyRequestsReplayOneInstruction() throws Exception {
        UUID transferId = UUID.randomUUID();
        CyclicBarrier barrier = new CyclicBarrier(10);
        ExecutorService pool = Executors.newFixedThreadPool(10);
        try {
            List<Future<ResponseEntity<Map>>> results = IntStream.range(0, 10).mapToObj(i -> pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                HttpHeaders headers = new HttpHeaders();
                headers.setContentType(MediaType.APPLICATION_JSON);
                headers.setBearerAuth("test-only-s3");
                headers.set("Idempotency-Key", "s10-test-same-key-" + transferId);
                Map<String, Object> body = Map.of("transfer_id", transferId.toString(), "dest_iban", "IR860120000000000000000003", "amount", 1000, "currency", "IRR");
                return http.exchange("http://localhost:" + port + "/api/v1/clearing-instructions", HttpMethod.POST,
                        new HttpEntity<>(body, headers), Map.class);
            })).toList();
            List<ResponseEntity<Map>> responses = new ArrayList<>();
            for (Future<ResponseEntity<Map>> future : results) responses.add(future.get(30, TimeUnit.SECONDS));
            assertThat(responses).allSatisfy(response -> assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED));
            assertThat(responses).extracting(response -> response.getBody().get("instruction_id"))
                    .containsOnly(transferId.toString());
            assertThat(jdbc.queryForObject("SELECT count(*) FROM settlement_transfers WHERE id = ?", Integer.class, transferId)).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @RepeatedTest(10)
    void concurrentWorkersClaimOneHundredCommandsExactlyOnce() throws Exception {
        when(engine.supports("RTGS")).thenReturn(true);
        when(engine.decide(any())).thenReturn(SettlementDecision.settled());
        for (int i = 0; i < 100; i++) {
            UUID id = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO settlement_transfers
                    (id, idempotency_key, correlation_id, destination_iban, amount, currency, settlement_type, status)
                    VALUES (?, ?, ?, ?, ?, 'IRR', 'RTGS', 'ACCEPTED')
                    """, id, "s10-test-batch-" + id, id.toString(), "IR860120000000000000000003", 1000L);
        }
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> first = pool.submit(() -> { barrier.await(); return processing.processPendingBatch(100); });
            Future<Integer> second = pool.submit(() -> { barrier.await(); return processing.processPendingBatch(100); });
            assertThat(first.get(30, TimeUnit.SECONDS) + second.get(30, TimeUnit.SECONDS)).isEqualTo(100);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM settlement_transfers WHERE idempotency_key LIKE 's10-test-batch-%' AND status='SETTLED'", Integer.class)).isEqualTo(100);
            List<UUID> expectedIds = jdbc.queryForList("SELECT id FROM settlement_transfers WHERE idempotency_key LIKE 's10-test-batch-%'", UUID.class);
            assertThat(jdbc.queryForList("""
                    SELECT o.transfer_id FROM settlement_result_outbox o
                    JOIN settlement_transfers t ON t.id = o.transfer_id
                    WHERE t.idempotency_key LIKE 's10-test-batch-%'
                    """, UUID.class)).containsExactlyInAnyOrderElementsOf(expectedIds);
            verify(engine, times(100)).decide(any());
        } finally {
            pool.shutdownNow();
        }
    }
}
