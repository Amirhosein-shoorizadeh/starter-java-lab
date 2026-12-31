package edu.softwarelab.starter.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import edu.softwarelab.starter.config.KafkaClustersConfig;
import edu.softwarelab.starter.dto.ExecuteExternalTransfer;
import edu.softwarelab.starter.dto.ExecuteExternalTransferResult;
import edu.softwarelab.starter.entity.SettlementStatus;
import edu.softwarelab.starter.entity.SettlementTransfer;
import edu.softwarelab.starter.exception.ValidationException;
import edu.softwarelab.starter.kafka.KafkaTopics;
import edu.softwarelab.starter.producer.SettlementKafkaProducer;
import edu.softwarelab.starter.service.KafkaTransferIngestionService;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.messaging.converter.MessageConversionException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SettlementKafkaConsumerTest {

    @Mock
    private KafkaTransferIngestionService ingestionService;

    @Mock
    private SettlementKafkaProducer s3Producer;

    @Mock
    private Acknowledgment acknowledgment;

    private InvalidTransferErrorHandler invalidTransferErrorHandler;
    private SettlementKafkaConsumer consumer;

    @BeforeEach
    void setUp() {
        invalidTransferErrorHandler = spy(new InvalidTransferErrorHandler(
                s3Producer,
                new ObjectMapper(),
                Clock.fixed(Instant.parse("2026-10-20T10:00:00Z"), ZoneOffset.UTC)));
        consumer = new SettlementKafkaConsumer(ingestionService, invalidTransferErrorHandler);
    }

    private ExecuteExternalTransfer sampleCommand(UUID txId) {
        ExecuteExternalTransfer cmd = new ExecuteExternalTransfer();
        cmd.setMessageId(UUID.randomUUID());
        cmd.setTransactionId(txId);
        cmd.setOperationId(UUID.randomUUID());
        cmd.setCorrelationId(UUID.randomUUID().toString());
        ExecuteExternalTransfer.TransferData data = new ExecuteExternalTransfer.TransferData();
        data.setDestIban("IR430120000000000000000001");
        data.setAmount(1_000_000L);
        data.setCurrency("IRR");
        data.setSettlementType("RTGS");
        cmd.setData(data);
        return cmd;
    }

    @Test
    @DisplayName("Offset فقط پس از ثبت موفق در دیتابیس تأیید می‌شود")
    void offsetIsAcknowledgedOnlyAfterSuccessfulDbPersistence() {
        UUID txId = UUID.randomUUID();
        ExecuteExternalTransfer command = sampleCommand(txId);
        SettlementTransfer persisted = new SettlementTransfer();
        persisted.setId(txId);
        persisted.setStatus(SettlementStatus.PENDING);
        when(ingestionService.ingestFromKafka(command, txId.toString())).thenReturn(persisted);

        consumer.consumeExecuteTransfer(
                command, txId.toString(), "corr-hdr",
                KafkaTopics.CMD_EXECUTE_TRANSFER, 0, 42L, acknowledgment);

        InOrder order = inOrder(ingestionService, acknowledgment);
        order.verify(ingestionService).ingestFromKafka(command, txId.toString());
        order.verify(acknowledgment).acknowledge();
        verifyNoMoreInteractions(acknowledgment);
    }

    @Test
    @DisplayName("در شکست ذخیره‌سازی دیتابیس Offset تأیید نمی‌شود و خطا برای حفظ قابلیت بازیابی بالا می‌آید")
    void dbPersistenceFailureNeverAcknowledgesOffset() {
        UUID txId = UUID.randomUUID();
        ExecuteExternalTransfer command = sampleCommand(txId);
        when(ingestionService.ingestFromKafka(command, txId.toString()))
                .thenThrow(new DataAccessResourceFailureException("PostgreSQL unavailable"));

        assertThatThrownBy(() -> consumer.consumeExecuteTransfer(
                command, txId.toString(), "corr-hdr",
                KafkaTopics.CMD_EXECUTE_TRANSFER, 0, 43L, acknowledgment))
                .isInstanceOf(DataAccessResourceFailureException.class);

        verify(acknowledgment, never()).acknowledge();
        verify(invalidTransferErrorHandler, never())
                .handleInvalidCommand(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("پیام نامعتبر علاوه بر عدم ثبت، پاسخ REJECTED به S3 می‌فرستد")
    void invalidMessageSendsRejectedReplyAndAcknowledgesPoisonPill() {
        UUID txId = UUID.randomUUID();
        ExecuteExternalTransfer command = sampleCommand(txId);
        when(s3Producer.sendTransferResult(any())).thenReturn(CompletableFuture.completedFuture(null));
        when(ingestionService.ingestFromKafka(command, txId.toString()))
                .thenThrow(new ValidationException("settlement_type", "Unsupported settlement_type"));

        consumer.consumeExecuteTransfer(
                command, txId.toString(), "corr-hdr",
                KafkaTopics.CMD_EXECUTE_TRANSFER, 0, 44L, acknowledgment);

        ArgumentCaptor<ExecuteExternalTransferResult> captor = ArgumentCaptor.forClass(ExecuteExternalTransferResult.class);
        verify(s3Producer).sendTransferResult(captor.capture());
        assertThat(captor.getValue().getOutcome()).isEqualTo("REJECTED");
        assertThat(captor.getValue().getTransactionId()).isEqualTo(txId);
        assertThat(captor.getValue().getError().getCode()).isEqualTo("VALIDATION_ERROR");
        verify(acknowledgment).acknowledge();
    }

    @Test
    @DisplayName("ErrorHandler کافکا برای خطای تبدیل پیام آن را رد و برای خطای دیتابیس بازیابی را حفظ می‌کند")
    void s3ErrorHandlerHandlesConversionErrorsButDoesNotRecoverDbFailures() {
        DefaultErrorHandler errorHandler = KafkaClustersConfig.createS3ErrorHandler(invalidTransferErrorHandler);
        ConsumerRecord<String, String> record = new ConsumerRecord<>(
                KafkaTopics.CMD_EXECUTE_TRANSFER, 0, 10L, "key-1", "{bad-json");
        Consumer<?, ?> mockConsumer = mock(Consumer.class);
        MessageListenerContainer container = mock(MessageListenerContainer.class);

        boolean conversionHandled = errorHandler.handleOne(
                new MessageConversionException("Malformed JSON"), record, mockConsumer, container);
        assertThat(conversionHandled).isTrue();
        verify(invalidTransferErrorHandler).handleUnreadableRecord(eq(record), any());

        boolean dbHandled = errorHandler.handleOne(
                new DataAccessResourceFailureException("DB down"), record, mockConsumer, container);
        assertThat(dbHandled).isFalse();
        assertThat(errorHandler.isAckAfterHandle()).isFalse();
    }
}
