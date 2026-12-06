package edu.softwarelab.starter;

import edu.softwarelab.starter.consumer.SettlementKafkaConsumer;
import edu.softwarelab.starter.dto.ExecuteExternalTransfer;
import edu.softwarelab.starter.engine.RtgsSettlementEngine;
import edu.softwarelab.starter.entity.SettlementStatus;
import edu.softwarelab.starter.entity.SettlementTransfer;
import edu.softwarelab.starter.entity.SettlementType;
import edu.softwarelab.starter.kafka.KafkaTopics;
import edu.softwarelab.starter.producer.SettlementKafkaProducer;
import edu.softwarelab.starter.repository.SettlementTransferRepository;
import edu.softwarelab.starter.service.RtgsDispatchQueue;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.data.domain.PageRequest;
import org.springframework.kafka.support.Acknowledgment;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class KafkaTransferIngestionIntegrationTest extends PostgresIntegrationTest {

    private static final String IBAN = "IR430120000000000000000001";

    @MockBean
    private RtgsSettlementEngine rtgsEngine;

    @MockBean
    private SettlementKafkaProducer s3Producer;

    @Autowired
    private SettlementKafkaConsumer consumer;

    @Autowired
    private SettlementTransferRepository repository;

    @Autowired
    private RtgsDispatchQueue dispatchQueue;

    @BeforeEach
    void setUp() {
        repository.deleteAll();
        dispatchQueue.clear();
    }

    private ExecuteExternalTransfer command(UUID txId, String settlementType) {
        ExecuteExternalTransfer cmd = new ExecuteExternalTransfer();
        cmd.setMessageId(UUID.randomUUID());
        cmd.setTransactionId(txId);
        cmd.setOperationId(UUID.randomUUID());
        cmd.setCorrelationId("corr-int-kafka");
        cmd.setOccurredAt(OffsetDateTime.now(ZoneOffset.UTC));
        ExecuteExternalTransfer.TransferData data = new ExecuteExternalTransfer.TransferData();
        data.setDestIban(IBAN);
        data.setAmount(2_500_000L);
        data.setCurrency("IRR");
        data.setSettlementType(settlementType);
        cmd.setData(data);
        return cmd;
    }

    @Test
    void validRtgsKafkaCommandSavesPendingAndStagesForSatnaWithoutExecutingEngine() {
        UUID txId = UUID.randomUUID();
        Acknowledgment ack = mock(Acknowledgment.class);

        consumer.consumeExecuteTransfer(
                command(txId, "RTGS"), txId.toString(), "corr-int-kafka",
                KafkaTopics.CMD_EXECUTE_TRANSFER, 0, 1L, ack);

        SettlementTransfer stored = repository.findById(txId).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(SettlementStatus.PENDING);
        assertThat(stored.getSettlementType()).isEqualTo(SettlementType.RTGS);
        assertThat(dispatchQueue.contains(txId)).isTrue();
        assertThat(repository.findAcceptedIdsByType(SettlementType.RTGS, PageRequest.of(0, 10)))
                .contains(txId);
        verify(ack, times(1)).acknowledge();
        verifyNoInteractions(rtgsEngine, s3Producer);
    }

    @Test
    void validAchKafkaCommandSavesPendingForBatchPaya() {
        UUID txId = UUID.randomUUID();
        Acknowledgment ack = mock(Acknowledgment.class);

        consumer.consumeExecuteTransfer(
                command(txId, "ACH"), txId.toString(), "corr-int-kafka",
                KafkaTopics.CMD_EXECUTE_TRANSFER, 0, 2L, ack);

        SettlementTransfer stored = repository.findById(txId).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(SettlementStatus.PENDING);
        assertThat(stored.getSettlementType()).isEqualTo(SettlementType.ACH);
        assertThat(dispatchQueue.contains(txId)).isFalse();
        assertThat(repository.findPendingBatchTransfers(PageRequest.of(0, 10)))
                .extracting(SettlementTransfer::getId)
                .contains(txId);
        verify(ack, times(1)).acknowledge();
        verifyNoInteractions(rtgsEngine, s3Producer);
    }

    @Test
    void invalidKafkaCommandDoesNotPersistPartialTransfer() {
        UUID txId = UUID.randomUUID();
        Acknowledgment ack = mock(Acknowledgment.class);
        ExecuteExternalTransfer invalid = command(txId, "UNKNOWN_TYPE");

        consumer.consumeExecuteTransfer(
                invalid, txId.toString(), "corr-int-kafka",
                KafkaTopics.CMD_EXECUTE_TRANSFER, 0, 3L, ack);

        assertThat(repository.count()).isZero();
        assertThat(dispatchQueue.size()).isZero();
        verify(ack, times(1)).acknowledge();
    }
}
