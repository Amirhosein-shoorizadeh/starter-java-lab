package edu.softwarelab.starter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.softwarelab.starter.repository.SettlementTransferRepository;
import edu.softwarelab.starter.service.IdempotencyKeyStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ClearingInstructionIdempotencyTest extends PostgresIntegrationTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .proxy(HttpClient.Builder.NO_PROXY)
            .build();

    @LocalServerPort
    private int port;

    @Autowired
    private SettlementTransferRepository transferRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private IdempotencyKeyStore idempotencyKeyStore;

    @BeforeEach
    void cleanDb() {
        jdbcTemplate.execute("DELETE FROM outbox");
        jdbcTemplate.execute("DELETE FROM idempotency_keys");
        transferRepository.deleteAll();
    }

    private HttpResponse<String> postInstruction(String idempotencyKey, String iban, long amount, String corrId) throws Exception {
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
                .header("Idempotency-Key", idempotencyKey)
                .header("X-Correlation-ID", corrId)
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        return HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    @Test
    void test1_firstRequestCreatesSingleClearingTransferAndStoresIdempotencyKey() throws Exception {
        String key = UUID.randomUUID().toString();

        HttpResponse<String> response = postInstruction(key, "IR430120000000000000000001", 2_500_000L, "corr-idem-1");

        assertThat(response.statusCode()).isEqualTo(202);
        assertThat(response.headers().firstValue("Idempotency-Replayed").orElse("")).isEqualTo("false");

        JsonNode json = JSON.readTree(response.body());
        assertThat(json.path("instruction_id").asText()).isNotBlank();
        assertThat(json.path("external_reference").asText()).startsWith("STL-");
        assertThat(json.path("status").asText()).isEqualTo("ACCEPTED");

        assertThat(transferRepository.count()).isEqualTo(1L);
        Integer keyRows = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM idempotency_keys WHERE key = ? AND status_code = 202",
                Integer.class, key);
        assertThat(keyRows).isEqualTo(1);
    }

    @Test
    void test2_repeatWithSameKeyAndSameBody_returnsSameResponseAndKeepsSingleEffect() throws Exception {
        String key = UUID.randomUUID().toString();
        String iban = "IR430120000000000000000001";

        HttpResponse<String> first = postInstruction(key, iban, 3_000_000L, "corr-idem-first");
        HttpResponse<String> second = postInstruction(key, iban, 3_000_000L, "corr-idem-second");

        assertThat(first.statusCode()).isEqualTo(202);
        assertThat(second.statusCode()).isEqualTo(202);
        assertThat(second.headers().firstValue("Idempotency-Replayed").orElse("")).isEqualTo("true");

        JsonNode firstJson = JSON.readTree(first.body());
        JsonNode secondJson = JSON.readTree(second.body());
        assertThat(secondJson).isEqualTo(firstJson);
        assertThat(transferRepository.count()).isEqualTo(1L);
    }

    @Test
    void test2b_concurrentSameKeyAndSameBody_producesSingleRowAndIdenticalResponse() throws Exception {
        String key = UUID.randomUUID().toString();
        String iban = "IR430120000000000000000001";
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<HttpResponse<String>>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            final int idx = i;
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return postInstruction(key, iban, 4_000_000L, "corr-concurrent-" + idx);
            }));
        }

        ready.await(5, TimeUnit.SECONDS);
        start.countDown();

        List<String> instructionIds = new ArrayList<>();
        for (Future<HttpResponse<String>> f : futures) {
            HttpResponse<String> r = f.get(15, TimeUnit.SECONDS);
            assertThat(r.statusCode()).isEqualTo(202);
            instructionIds.add(JSON.readTree(r.body()).path("instruction_id").asText());
        }
        pool.shutdown();

        Set<String> uniqueIds = instructionIds.stream().collect(Collectors.toSet());
        assertThat(uniqueIds).hasSize(1);
        assertThat(transferRepository.count()).isEqualTo(1L);
    }

    @Test
    void test3_sameKeyWithDifferentBody_returns409IdempotencyKeyReused() throws Exception {
        String key = UUID.randomUUID().toString();
        HttpResponse<String> first = postInstruction(key, "IR430120000000000000000001", 2_500_000L, "corr-reuse-1");
        assertThat(first.statusCode()).isEqualTo(202);

        HttpResponse<String> conflict = postInstruction(key, "IR430120000000000000000001", 9_999_999L, "corr-reuse-2");

        assertThat(conflict.statusCode()).isEqualTo(409);
        assertThat(conflict.headers().firstValue("Content-Type").orElse("")).startsWith("application/problem+json");

        JsonNode problem = JSON.readTree(conflict.body());
        assertThat(problem.path("status").asInt()).isEqualTo(409);
        assertThat(problem.path("code").asText()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(problem.path("correlation_id").asText()).isEqualTo("corr-reuse-2");
        assertThat(transferRepository.count()).isEqualTo(1L);
        assertThat(transferRepository.findAll().get(0).getAmount()).isEqualTo(2_500_000L);
    }

    @Test
    void retentionIsAtLeast24HoursAndPurgeRemovesOnlyExpiredEntries() {
        assertThat(idempotencyKeyStore.getRetentionHours()).isGreaterThanOrEqualTo(24);

        jdbcTemplate.update(
                "INSERT INTO idempotency_keys(key, operation, request_hash, status_code, created_at) " +
                        "VALUES ('old-key', 'POST /api/v1/clearing-instructions', 'h1', 202, now() - interval '25 hours')");
        jdbcTemplate.update(
                "INSERT INTO idempotency_keys(key, operation, request_hash, status_code, created_at) " +
                        "VALUES ('fresh-key', 'POST /api/v1/clearing-instructions', 'h2', 202, now() - interval '23 hours')");

        int purged = idempotencyKeyStore.purgeExpiredKeys();
        assertThat(purged).isEqualTo(1);

        Integer remaining = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM idempotency_keys WHERE key = 'fresh-key'", Integer.class);
        assertThat(remaining).isEqualTo(1);
    }
}
