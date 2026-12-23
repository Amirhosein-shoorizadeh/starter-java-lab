package edu.softwarelab.starter;

import edu.softwarelab.starter.dto.ExecuteExternalTransfer;
import edu.softwarelab.starter.config.FaultSimulatorSettings;
import edu.softwarelab.starter.config.FaultSimulatorSettings.FailureType;
import edu.softwarelab.starter.config.FaultSimulatorSettings.Policy;
import edu.softwarelab.starter.config.FaultSimulatorSettings.PolicyOverride;
import edu.softwarelab.starter.engine.NetworkFaultSimulator;
import edu.softwarelab.starter.engine.NetworkFaultSimulator.Engine;
import edu.softwarelab.starter.engine.ScriptedNetworkFaultSimulator;
import edu.softwarelab.starter.engine.RtgsSettlementEngine;
import edu.softwarelab.starter.engine.SettlementDecision;
import edu.softwarelab.starter.engine.TransientSettlementException;
import edu.softwarelab.starter.entity.SettlementTransfer;
import edu.softwarelab.starter.producer.SettlementKafkaProducer;
import edu.softwarelab.starter.scheduler.SettlementBatchWorker;
import edu.softwarelab.starter.scheduler.SettlementOutboxPublisher;
import edu.softwarelab.starter.repository.SettlementTransferRepository;
import edu.softwarelab.starter.service.SettlementProcessingService;
import edu.softwarelab.starter.service.SettlementProcessingService.ProcessingOutcome;
import edu.softwarelab.starter.service.SettlementStateService;
import edu.softwarelab.starter.service.TransferIngestionService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.TestPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.random.RandomGenerator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@SpringBootTest
@TestPropertySource(properties = {
        "kafka.listeners.auto-startup=false",
        "settlement.rtgs.latency-ms=0",
        "settlement.worker.enabled=false",
        "settlement.outbox.publisher-enabled=false"
})
class SettlementProcessingFlowTest {

    private static final String IBAN = "IR000120000000000000000002";

    @MockBean
    RtgsSettlementEngine engine;

    @MockBean NetworkFaultSimulator faultSimulator;

    /** اگر موتور/سرویس‌ها به Kafka چیزی بفرستند، تست می‌شکند (معیار ۷). */
    @MockBean
    SettlementKafkaProducer s3Producer;

    @MockBean SettlementBatchWorker batchWorker;
    @MockBean SettlementOutboxPublisher outboxPublisher;

    @Autowired SettlementProcessingService processing;
    @Autowired SettlementStateService state;
    @Autowired TransferIngestionService ingestion;
    @Autowired SettlementTransferRepository repository;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        repository.deleteAll();
        when(engine.supports(anyString())).thenAnswer(inv -> "RTGS".equals(inv.getArgument(0)));
        when(engine.decide(any())).thenReturn(SettlementDecision.settled());
    }

    // متد save اصلاح شد تا همان String استاندارد پروژه را دریافت کند
    private SettlementTransfer save(String type, String status) {
        SettlementTransfer t = new SettlementTransfer();
        t.setId(UUID.randomUUID());
        t.setIdempotencyKey("idem-" + UUID.randomUUID());
        t.setCorrelationId("corr");
        t.setDestinationIban(IBAN);
        t.setAmount(2_500_000L);
        t.setSettlementType(type);
        t.setStatus(status);
        return repository.save(t);
    }

    private SettlementTransfer reload(UUID id) {
        return repository.findById(id).orElseThrow();
    }

    // متد Command اصلاح شد تا از TransferData و Setterهای استاندارد استفاده کند
    private ExecuteExternalTransfer command(UUID transactionId, UUID operationId) {
        ExecuteExternalTransfer cmd = new ExecuteExternalTransfer();
        cmd.setTransactionId(transactionId);
        cmd.setOperationId(operationId);
        cmd.setCorrelationId("corr-1");
        cmd.setMessageType("ExecuteExternalTransfer.v3");
        cmd.setProducer("S3-PAY");
        cmd.setSchemaVersion("3.0");
        cmd.setOccurredAt(OffsetDateTime.now());

        ExecuteExternalTransfer.TransferData data = new ExecuteExternalTransfer.TransferData();
        data.setDestIban(IBAN);
        data.setAmount(2_500_000L);
        data.setCurrency("IRR");

        cmd.setData(data);
        return cmd;
    }

    @Test
    void settlesAcceptedRtgsTransfer() {
        SettlementTransfer t = save("RTGS", "ACCEPTED");

        assertThat(processing.process(t.getId())).isEqualTo(ProcessingOutcome.SETTLED);

        SettlementTransfer after = reload(t.getId());
        assertThat(after.getStatus()).isEqualTo("SETTLED");
        assertThat(after.getSettledAt()).isNotNull();
        assertThat(after.getAttemptCount()).isEqualTo(1);
    }

    @Test
    void recordsBusinessFailure() {
        when(engine.decide(any())).thenReturn(SettlementDecision.failed("DESTINATION_BANK_REJECTED", "no"));
        SettlementTransfer t = save("RTGS", "ACCEPTED");

        assertThat(processing.process(t.getId())).isEqualTo(ProcessingOutcome.FAILED);

        SettlementTransfer after = reload(t.getId());
        assertThat(after.getStatus()).isEqualTo("FAILED");
        assertThat(after.getFailureCode()).isEqualTo("DESTINATION_BANK_REJECTED");
        assertThat(after.getSettledAt()).isNotNull();
    }

    @Test
    void finalizedTransferIsNeverReprocessed() {
        SettlementTransfer t = save("RTGS", "SETTLED");

        assertThat(processing.process(t.getId())).isEqualTo(ProcessingOutcome.SKIPPED);

        verify(engine, never()).decide(any());
        assertThat(reload(t.getId()).getStatus()).isEqualTo("SETTLED");
    }

    @Test
    void nonRtgsTransferIsLeftAlone() {
        SettlementTransfer t = save("PAYA", "ACCEPTED");

        assertThat(processing.process(t.getId())).isEqualTo(ProcessingOutcome.SKIPPED);

        verify(engine, never()).decide(any());
        assertThat(reload(t.getId()).getStatus()).isEqualTo("ACCEPTED");
    }

    @Test
    void simulatedRtgsTimeoutNeverFinalizesAndLaterAttemptSettles() throws InterruptedException {
        RandomGenerator random = mock(RandomGenerator.class);
        when(random.nextDouble()).thenReturn(0.0, 0.0, 0.0, 0.0, 0.5);
        when(random.nextInt(2)).thenReturn(1);
        when(random.nextLong(10, 21)).thenReturn(10L, 20L, 15L, 10L, 20L);
        ScriptedNetworkFaultSimulator simulator = connectSimulator(true, random);
        SettlementTransfer transfer = save("RTGS", "ACCEPTED");

        for (int attempt = 0; attempt < 4; attempt++) {
            assertThat(processing.process(transfer.getId())).isEqualTo(ProcessingOutcome.RETRY_LATER);
        }
        SettlementTransfer pending = reload(transfer.getId());
        assertThat(pending.getStatus()).isEqualTo("ACCEPTED");
        assertThat(pending.getSettledAt()).isNull();
        assertThat(pending.getFailureCode()).isNull();
        assertThat(resultCount(transfer.getId())).isZero();
        verify(engine, never()).decide(any());

        assertThat(processing.process(transfer.getId())).isEqualTo(ProcessingOutcome.SETTLED);
        assertThat(processing.process(transfer.getId())).isEqualTo(ProcessingOutcome.SKIPPED);
        assertThat(reload(transfer.getId()).getStatus()).isEqualTo("SETTLED");
        assertThat(resultCount(transfer.getId())).isEqualTo(1);
        assertThat(simulator.delays()).containsExactly(10L, 20L, 15L, 10L, 20L);
        verify(engine, times(1)).decide(any());
    }

    @Test
    void achUsesItsOwnPolicyAndStaysPendingWithoutAnEngine() throws InterruptedException {
        RandomGenerator random = mock(RandomGenerator.class);
        when(random.nextDouble()).thenReturn(0.24, 0.25);
        ScriptedNetworkFaultSimulator simulator = connectSimulator(true, random);
        SettlementTransfer transfer = save("ACH", "PENDING");

        assertThat(processing.process(transfer.getId())).isEqualTo(ProcessingOutcome.RETRY_LATER);
        assertThat(processing.process(transfer.getId())).isEqualTo(ProcessingOutcome.SKIPPED);
        assertThat(reload(transfer.getId()).getStatus()).isEqualTo("ACCEPTED");
        assertThat(reload(transfer.getId()).getSettledAt()).isNull();
        assertThat(resultCount(transfer.getId())).isZero();
        assertThat(simulator.delays()).containsExactly(30L, 30L);
        verify(faultSimulator, times(2)).beforeExecution(Engine.ACH);
        verify(engine, never()).decide(any());
    }

    @Test
    void disabledFaultInjectionLeavesProcessingUnchanged() throws InterruptedException {
        RandomGenerator random = mock(RandomGenerator.class);
        ScriptedNetworkFaultSimulator simulator = connectSimulator(false, random);
        UUID rtgsId = save("RTGS", "ACCEPTED").getId();
        UUID achId = save("ACH", "PENDING").getId();

        assertThat(processing.process(rtgsId)).isEqualTo(ProcessingOutcome.SETTLED);
        assertThat(processing.process(achId)).isEqualTo(ProcessingOutcome.SKIPPED);
        assertThat(reload(achId).getStatus()).isEqualTo("PENDING");
        assertThat(resultCount(rtgsId)).isEqualTo(1);
        assertThat(resultCount(achId)).isZero();
        assertThat(simulator.delays()).isEmpty();
        verifyNoInteractions(random);
    }

    private ScriptedNetworkFaultSimulator connectSimulator(boolean enabled, RandomGenerator random)
            throws InterruptedException {
        var settings = new FaultSimulatorSettings(enabled,
                new Policy(0.5, 10, 20, List.of(FailureType.CONNECTION_RESET, FailureType.TIMEOUT)),
                new PolicyOverride(null, null, null, null),
                new PolicyOverride(0.25, 30L, 30L, List.of(FailureType.TRANSIENT_NETWORK_ERROR)));
        var simulator = new ScriptedNetworkFaultSimulator(settings, random);
        when(faultSimulator.isEnabled()).thenAnswer(call -> simulator.isEnabled());
        when(faultSimulator.beforeExecution(any(Engine.class)))
                .thenAnswer(call -> simulator.beforeExecution(call.getArgument(0)));
        return simulator;
    }

    private int resultCount(UUID transferId) {
        return jdbc.queryForObject("SELECT count(*) FROM settlement_result_outbox WHERE transfer_id = ?",
                Integer.class, transferId);
    }

    @Test
    void recoveredAttemptCannotReleaseOrFinalizeNewClaim() {
        UUID transferId = save("RTGS", "ACCEPTED").getId();
        assertThat(state.claim(transferId, 0)).isTrue();
        state.recoverStuck(Duration.ofSeconds(-1));
        assertThat(state.claim(transferId, 1)).isTrue();

        assertThat(state.release(transferId, 1)).isFalse();
        assertThat(state.finalizeTransfer(transferId, 1, SettlementDecision.failed("STALE", "stale")))
                .isFalse();
        assertThat(state.finalizeTransfer(transferId, 2, SettlementDecision.settled())).isTrue();
        assertThat(reload(transferId).getStatus()).isEqualTo("SETTLED");
    }

    @Test
    void transientFailureDoesNotFinalizeAndRetrySucceeds() {
        when(engine.decide(any()))
                .thenThrow(new TransientSettlementException("timeout"))
                .thenReturn(SettlementDecision.settled());
        SettlementTransfer t = save("RTGS", "ACCEPTED");

        assertThat(processing.process(t.getId())).isEqualTo(ProcessingOutcome.RETRY_LATER);
        SettlementTransfer mid = reload(t.getId());
        assertThat(mid.getStatus()).isEqualTo("ACCEPTED");
        assertThat(mid.getSettledAt()).isNull();

        assertThat(processing.process(t.getId())).isEqualTo(ProcessingOutcome.SETTLED);
        SettlementTransfer after = reload(t.getId());
        assertThat(after.getStatus()).isEqualTo("SETTLED");
        assertThat(after.getAttemptCount()).isEqualTo(2);
    }

    @Test
    void repeatedTransientFailuresEndInRetryExhausted() {
        when(engine.decide(any())).thenThrow(new TransientSettlementException("timeout"));
        SettlementTransfer t = save("RTGS", "ACCEPTED");

        assertThat(processing.process(t.getId())).isEqualTo(ProcessingOutcome.RETRY_LATER);
        assertThat(processing.process(t.getId())).isEqualTo(ProcessingOutcome.RETRY_LATER);
        assertThat(processing.process(t.getId())).isEqualTo(ProcessingOutcome.FAILED);

        SettlementTransfer after = reload(t.getId());
        assertThat(after.getStatus()).isEqualTo("FAILED");
        assertThat(after.getFailureCode()).isEqualTo("RETRY_EXHAUSTED");
    }

    @Test
    void concurrentProcessingYieldsExactlyOneResult() throws Exception {
        AtomicInteger decideCalls = new AtomicInteger();
        when(engine.decide(any())).thenAnswer(inv -> {
            decideCalls.incrementAndGet();
            Thread.sleep(100);
            return SettlementDecision.settled();
        });
        SettlementTransfer t = save("RTGS", "ACCEPTED");

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ProcessingOutcome>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                return processing.process(t.getId());
            }));
        }
        start.countDown();
        int settled = 0;
        for (Future<ProcessingOutcome> f : futures) {
            if (f.get(10, TimeUnit.SECONDS) == ProcessingOutcome.SETTLED) {
                settled++;
            }
        }
        pool.shutdown();

        assertThat(settled).isEqualTo(1);
        assertThat(decideCalls.get()).isEqualTo(1);
        assertThat(reload(t.getId()).getStatus()).isEqualTo("SETTLED");
    }

    @Test
    void stuckProcessingTransferIsRecovered() {
        SettlementTransfer t = save("RTGS", "PROCESSING");
        t.setProcessingStartedAt(OffsetDateTime.now().minusMinutes(10));
        repository.save(t);

        assertThat(state.recoverStuck(Duration.ofMinutes(1))).isEqualTo(1);

        assertThat(reload(t.getId()).getStatus()).isEqualTo("ACCEPTED");
    }

    @Test
    void ingestionPersistsFirstThenProcessesAfterCommit() {
        UUID txId = UUID.randomUUID();
        when(engine.decide(any())).thenAnswer(inv -> {
            SettlementTransfer t = inv.getArgument(0);
            assertThat(repository.findById(t.getId())).isPresent();
            return SettlementDecision.settled();
        });

        ingestion.accept(command(txId, UUID.randomUUID()));

        SettlementTransfer after = reload(txId);
        assertThat(after.getStatus()).isEqualTo("SETTLED");
        assertThat(after.getSettlementType()).isEqualTo("RTGS");
        assertThat(after.getSourceIban()).isNull();
        verifyNoInteractions(s3Producer);
    }

    @Test
    void duplicateCommandIsPersistedAndProcessedOnce() {
        UUID txId = UUID.randomUUID();
        UUID opId = UUID.randomUUID();

        ingestion.accept(command(txId, opId));
        ingestion.accept(command(txId, opId));

        assertThat(repository.count()).isEqualTo(1);
        verify(engine, times(1)).decide(any());
    }
}
