package edu.softwarelab.starter.scheduler;

import com.fasterxml.jackson.databind.ObjectMapper;
import edu.softwarelab.starter.PostgresIntegrationTest;
import edu.softwarelab.starter.dto.ExecuteExternalTransferResult;
import edu.softwarelab.starter.engine.SettlementDecision;
import edu.softwarelab.starter.entity.SettlementTransfer;
import edu.softwarelab.starter.producer.SettlementKafkaProducer;
import edu.softwarelab.starter.repository.SettlementTransferRepository;
import edu.softwarelab.starter.service.SettlementStateService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class SettlementOutboxPublisherTest extends PostgresIntegrationTest {

    @MockBean
    private SettlementKafkaProducer producer;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private SettlementTransferRepository transferRepository;

    @Autowired
    private SettlementStateService stateService;

    private SettlementOutboxPublisher publisher;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM settlement_result_outbox");
        transferRepository.deleteAll();
        publisher = new SettlementOutboxPublisher(jdbc, mapper, producer, transactionManager, 50);
    }

    private void createOutboxEntry() {
        UUID id = UUID.randomUUID();
        SettlementTransfer t = new SettlementTransfer();
        t.setId(id);
        t.setIdempotencyKey("outbox-" + id);
        t.setCorrelationId("corr-" + id);
        t.setDestinationIban("IR430120000000000000000001");
        t.setAmount(10_000L);
        t.setSettlementType("RTGS");
        t.setStatus("ACCEPTED");
        transferRepository.save(t);
        assertThat(stateService.claim(id, 0)).isTrue();
        assertThat(stateService.finalizeTransfer(id, 1, SettlementDecision.settled())).isTrue();
    }

    @Test
    void abortsBatchOnFirstKafkaFailureAndReleasesRemainingRowsToPending() {
        createOutboxEntry();
        createOutboxEntry();
        createOutboxEntry();

        CompletableFuture<org.springframework.kafka.support.SendResult<String, Object>> failed = new CompletableFuture<>();
        failed.completeExceptionally(new RuntimeException("Kafka broker down"));
        when(producer.sendTransferResult(any(ExecuteExternalTransferResult.class))).thenReturn(failed);

        publisher.publishPending();

        // با اولین شکست، برای بقیه‌ی پیام‌ها تماس گرفته نمی‌شود
        verify(producer, times(1)).sendTransferResult(any());
        Integer pendingCount = jdbc.queryForObject(
                "SELECT count(*) FROM settlement_result_outbox WHERE status = 'PENDING'",
                Integer.class);
        assertThat(pendingCount).isEqualTo(3);
    }
}
