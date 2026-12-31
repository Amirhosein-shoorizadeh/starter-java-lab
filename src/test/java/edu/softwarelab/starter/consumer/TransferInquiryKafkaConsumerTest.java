package edu.softwarelab.starter.consumer;

import edu.softwarelab.starter.dto.InquireExternalTransfer;
import edu.softwarelab.starter.dto.InquireExternalTransferResult;
import edu.softwarelab.starter.entity.SettlementStatus;
import edu.softwarelab.starter.entity.SettlementTransfer;
import edu.softwarelab.starter.producer.SettlementKafkaProducer;
import edu.softwarelab.starter.repository.SettlementTransferRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.support.Acknowledgment;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TransferInquiryKafkaConsumerTest {

    @Mock
    private SettlementTransferRepository repository;

    @Mock
    private SettlementKafkaProducer s3Producer;

    @Mock
    private Acknowledgment acknowledgment;

    private TransferInquiryKafkaConsumer consumer;

    @BeforeEach
    void setUp() {
        consumer = new TransferInquiryKafkaConsumer(
                repository,
                s3Producer,
                Clock.fixed(Instant.parse("2026-10-20T12:00:00Z"), ZoneOffset.UTC));
        when(s3Producer.sendInquireResult(any())).thenReturn(CompletableFuture.completedFuture(null));
    }

    private InquireExternalTransfer inquiry(UUID txId) {
        InquireExternalTransfer cmd = new InquireExternalTransfer();
        cmd.setMessageId(UUID.randomUUID());
        cmd.setTransactionId(txId);
        cmd.setCorrelationId(UUID.randomUUID().toString());
        cmd.setOperationId(UUID.randomUUID());
        cmd.setData(Map.of());
        return cmd;
    }

    @Test
    void existingSettledTransferReturnsAppliedSnapshot() {
        UUID txId = UUID.randomUUID();
        SettlementTransfer transfer = new SettlementTransfer();
        transfer.setId(txId);
        transfer.setDestinationIban("IR430120000000000000000001");
        transfer.setAmount(2_500_000L);
        transfer.setCurrency("IRR");
        transfer.setStatus(SettlementStatus.SETTLED_CONFIRMED);
        transfer.setSettledAt(OffsetDateTime.parse("2026-10-20T11:30:00Z"));

        when(repository.findById(txId)).thenReturn(Optional.of(transfer));

        consumer.consumeInquireTransfer(inquiry(txId), txId.toString(), null, acknowledgment);

        ArgumentCaptor<InquireExternalTransferResult> captor = ArgumentCaptor.forClass(InquireExternalTransferResult.class);
        verify(s3Producer).sendInquireResult(captor.capture());
        InquireExternalTransferResult reply = captor.getValue();
        assertThat(reply.getOutcome()).isEqualTo("APPLIED");
        assertThat(reply.getData().getStatus()).isEqualTo("SETTLED");
        assertThat(reply.getData().getAmount()).isEqualTo(2_500_000L);
        verify(acknowledgment).acknowledge();
    }

    @Test
    void unknownTransferReturnsRejectedNotFound() {
        UUID txId = UUID.randomUUID();
        when(repository.findById(txId)).thenReturn(Optional.empty());

        consumer.consumeInquireTransfer(inquiry(txId), txId.toString(), null, acknowledgment);

        ArgumentCaptor<InquireExternalTransferResult> captor = ArgumentCaptor.forClass(InquireExternalTransferResult.class);
        verify(s3Producer).sendInquireResult(captor.capture());
        InquireExternalTransferResult reply = captor.getValue();
        assertThat(reply.getOutcome()).isEqualTo("REJECTED");
        assertThat(reply.getError().getCode()).isEqualTo("NOT_FOUND");
        assertThat(reply.getError().getProblem().getStatus()).isEqualTo(404);
        verify(acknowledgment).acknowledge();
    }
}
