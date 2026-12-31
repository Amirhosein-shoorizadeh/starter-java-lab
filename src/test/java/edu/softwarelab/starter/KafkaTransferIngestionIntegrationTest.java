package edu.softwarelab.starter;

import com.fasterxml.jackson.databind.ObjectMapper;
import edu.softwarelab.starter.consumer.SettlementKafkaConsumer;
import edu.softwarelab.starter.dto.ExecuteExternalTransfer;
import edu.softwarelab.starter.dto.ExecuteExternalTransferResult;
import edu.softwarelab.starter.engine.RtgsSettlementEngine;
import edu.softwarelab.starter.engine.SettlementDecision;
import edu.softwarelab.starter.entity.SettlementStatus;
import edu.softwarelab.starter.entity.SettlementTransfer;
import edu.softwarelab.starter.entity.SettlementType;
import edu.softwarelab.starter.kafka.KafkaTopics;
import edu.softwarelab.starter.producer.SettlementKafkaProducer;
import edu.softwarelab.starter.repository.SettlementTransferRepository;
import edu.softwarelab.starter.service.SettlementProcessingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.kafka.support.Acknowledgment;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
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
    private SettlementProcessingService processingService;

    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        repository.deleteAll();
        when(rtgsEngine.supports(anyString())).thenAnswer(inv -> SettlementType.isImmediateRtgs(inv.getArgument(0)));
        when(rtgsEngine.decide(any())).thenReturn(SettlementDecision.settled());
        when(s3Producer.sendTransferResult(any())).thenReturn(CompletableFuture.completedFuture(null));
    }

    private ExecuteExternalTransfer command(UUID txId, String settlementType) {
        ExecuteExternalTransfer cmd = new ExecuteExternalTransfer();
        cmd.setMessageId(UUID.randomUUID());
        cmd.setTransactionId(txId);
        cmd.setOperationId(UUID.randomUUID());
        cmd.setCorrelationId(UUID.randomUUID().toString());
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
    void kafkaTransferWithoutSettlementTypeDefaultsToRtgsAndBatchWorkerSettlesIt() {
        UUID txId = UUID.randomUUID();
        Acknowledgment ack = mock(Acknowledgment.class);

        consumer.consumeExecuteTransfer(
                command(txId, null), txId.toString(), null,
                KafkaTopics.CMD_EXECUTE_TRANSFER, 0, 1L, ack);

        SettlementTransfer pending = repository.findById(txId).orElseThrow();
        assertThat(pending.getStatus()).isEqualTo(SettlementStatus.PENDING);
        assertThat(pending.getSettlementType()).isEqualTo(SettlementType.RTGS);
        verify(ack, times(1)).acknowledge();

        int claimed = processingService.processPendingBatch(10);
        assertThat(claimed).isEqualTo(1);

        SettlementTransfer settled = repository.findById(txId).orElseThrow();
        assertThat(settled.getStatus()).isEqualTo(SettlementStatus.SETTLED);
        assertThat(settled.getSettledAt()).isNotNull();
    }

    @Test
    void kafkaAchSatnaAndPayaTransfersAreAllPickedUpAndSettled() {
        UUID satnaId = UUID.randomUUID();
        UUID achId = UUID.randomUUID();
        UUID payaId = UUID.randomUUID();
        Acknowledgment ack = mock(Acknowledgment.class);

        consumer.consumeExecuteTransfer(command(satnaId, "SATNA"), satnaId.toString(), null,
                KafkaTopics.CMD_EXECUTE_TRANSFER, 0, 1L, ack);
        consumer.consumeExecuteTransfer(command(achId, "ACH"), achId.toString(), null,
                KafkaTopics.CMD_EXECUTE_TRANSFER, 0, 2L, ack);
        consumer.consumeExecuteTransfer(command(payaId, "PAYA"), payaId.toString(), null,
                KafkaTopics.CMD_EXECUTE_TRANSFER, 0, 3L, ack);

        int claimed = processingService.processPendingBatch(10);
        assertThat(claimed).isEqualTo(3);

        assertThat(repository.findById(satnaId).orElseThrow().getStatus()).isEqualTo(SettlementStatus.SETTLED);
        assertThat(repository.findById(achId).orElseThrow().getStatus()).isEqualTo(SettlementStatus.SETTLED);
        assertThat(repository.findById(payaId).orElseThrow().getStatus()).isEqualTo(SettlementStatus.SETTLED);
    }

    @Test
    void duplicateKafkaCommandDoesNotOverwriteSettledTransfer() {
        UUID txId = UUID.randomUUID();
        ExecuteExternalTransfer cmd = command(txId, "RTGS");
        Acknowledgment ack = mock(Acknowledgment.class);

        consumer.consumeExecuteTransfer(cmd, txId.toString(), null,
                KafkaTopics.CMD_EXECUTE_TRANSFER, 0, 1L, ack);
        processingService.processPendingBatch(10);

        SettlementTransfer settledBefore = repository.findById(txId).orElseThrow();
        assertThat(settledBefore.getStatus()).isEqualTo(SettlementStatus.SETTLED);

        consumer.consumeExecuteTransfer(cmd, txId.toString(), null,
                KafkaTopics.CMD_EXECUTE_TRANSFER, 0, 2L, ack);

        SettlementTransfer afterDuplicate = repository.findById(txId).orElseThrow();
        assertThat(afterDuplicate.getStatus()).isEqualTo(SettlementStatus.SETTLED);
        assertThat(afterDuplicate.getSettledAt()).isEqualTo(settledBefore.getSettledAt());
    }

    @Test
    void invalidKafkaCommandSendsRejectedResultAndDoesNotPersist() {
        UUID txId = UUID.randomUUID();
        Acknowledgment ack = mock(Acknowledgment.class);
        ExecuteExternalTransfer invalid = command(txId, "UNKNOWN_TYPE");

        consumer.consumeExecuteTransfer(
                invalid, txId.toString(), null,
                KafkaTopics.CMD_EXECUTE_TRANSFER, 0, 3L, ack);

        assertThat(repository.count()).isZero();
        verify(ack, times(1)).acknowledge();

        ArgumentCaptor<ExecuteExternalTransferResult> captor = ArgumentCaptor.forClass(ExecuteExternalTransferResult.class);
        verify(s3Producer).sendTransferResult(captor.capture());
        assertThat(captor.getValue().getOutcome()).isEqualTo("REJECTED");
        assertThat(captor.getValue().getTransactionId()).isEqualTo(txId);
        assertThat(captor.getValue().getError().getCode()).isEqualTo("VALIDATION_ERROR");
    }

    @Test
    void objectMapperRejectsDecimalAmountForKafkaPayload() {
        String jsonWithDecimal = """
                {
                  "message_id": "%s",
                  "transaction_id": "%s",
                  "correlation_id": "%s",
                  "operation_id": "%s",
                  "data": { "dest_iban": "%s", "amount": 1.7, "currency": "IRR" }
                }
                """.formatted(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), IBAN);

        assertThatThrownBy(() -> objectMapper.readValue(jsonWithDecimal, ExecuteExternalTransfer.class))
                .isInstanceOf(Exception.class);
    }
}
