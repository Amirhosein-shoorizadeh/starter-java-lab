package edu.softwarelab.starter;

import edu.softwarelab.starter.dto.ExecuteExternalTransfer;
import edu.softwarelab.starter.engine.RtgsSettlementEngine;
import edu.softwarelab.starter.engine.SettlementDecision;
import edu.softwarelab.starter.entity.SettlementStatus;
import edu.softwarelab.starter.entity.SettlementTransfer;
import edu.softwarelab.starter.exception.IdempotencyConflictException;
import edu.softwarelab.starter.producer.SettlementKafkaProducer;
import edu.softwarelab.starter.repository.SettlementTransferRepository;
import edu.softwarelab.starter.service.TransferIngestionResult;
import edu.softwarelab.starter.service.TransferIngestionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class TransferIdempotencyIntegrationTest extends PostgresIntegrationTest {

    private static final String IBAN = "IR000120000000000000000002";

    @MockBean
    private RtgsSettlementEngine engine;

    @MockBean
    private SettlementKafkaProducer s3Producer;

    @Autowired
    private TransferIngestionService ingestion;

    @Autowired
    private SettlementTransferRepository repository;

    @BeforeEach
    void setUp() {
        repository.deleteAll();
        when(engine.supports(anyString())).thenAnswer(inv -> "RTGS".equals(inv.getArgument(0)));
        when(engine.decide(any())).thenReturn(SettlementDecision.settled());
    }

    private ExecuteExternalTransfer command(UUID txId, UUID opId, long amount) {
        ExecuteExternalTransfer cmd = new ExecuteExternalTransfer();
        cmd.setMessageId(UUID.randomUUID());
        cmd.setTransactionId(txId);
        cmd.setOperationId(opId);
        cmd.setCorrelationId("corr-int");
        cmd.setOccurredAt(OffsetDateTime.now(ZoneOffset.UTC));
        ExecuteExternalTransfer.TransferData data = new ExecuteExternalTransfer.TransferData();
        data.setDestIban(IBAN);
        data.setAmount(amount);
        data.setCurrency("IRR");
        cmd.setData(data);
        return cmd;
    }

    @Test
    void concurrentDuplicateSubmissionsCreateSingleRecordAndRunEngineOnce() throws Exception {
        UUID txId = UUID.randomUUID();
        UUID opId = UUID.randomUUID();

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<TransferIngestionResult>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return ingestion.acceptIdempotently(command(txId, opId, 2_500_000L));
            }));
        }

        ready.await(5, TimeUnit.SECONDS);
        start.countDown();

        long created = 0;
        for (Future<TransferIngestionResult> f : futures) {
            if (f.get(15, TimeUnit.SECONDS).outcome() == TransferIngestionResult.Outcome.CREATED) {
                created++;
            }
        }
        pool.shutdown();

        assertThat(created).isEqualTo(1);
        assertThat(repository.count()).isEqualTo(1);
        verify(engine, times(1)).decide(any());
        verifyNoInteractions(s3Producer);
    }

    @Test
    void pendingTransferDuplicateDoesNotStartAnotherSettlementExecution() {
        UUID txId = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        SettlementTransfer pending = new SettlementTransfer();
        pending.setId(txId);
        pending.setIdempotencyKey(opId.toString());
        pending.setCorrelationId("corr-pending");
        pending.setDestinationIban(IBAN);
        pending.setAmount(2_500_000L);
        pending.setCurrency("IRR");
        pending.setSettlementType("RTGS");
        pending.setStatus(SettlementStatus.PENDING);
        repository.saveAndFlush(pending);

        TransferIngestionResult result = ingestion.acceptIdempotently(command(txId, opId, 2_500_000L));

        assertThat(result.outcome()).isEqualTo(TransferIngestionResult.Outcome.DUPLICATE_PENDING);
        assertThat(result.status()).isEqualTo(SettlementStatus.PENDING);
        verify(engine, never()).decide(any());
    }

    @Test
    void reusedKeyWithDifferentPayloadThrowsConflictAndPreservesOriginal() {
        UUID txId = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        ingestion.acceptIdempotently(command(txId, opId, 2_500_000L));

        assertThatThrownBy(() -> ingestion.acceptIdempotently(command(txId, opId, 3_000_000L)))
                .isInstanceOf(IdempotencyConflictException.class);

        SettlementTransfer stored = repository.findById(txId).orElseThrow();
        assertThat(stored.getAmount()).isEqualTo(2_500_000L);
        assertThat(stored.getStatus()).isEqualTo(SettlementStatus.SETTLED);
        verify(engine, times(1)).decide(any());
    }
}
