package edu.softwarelab.starter.service;

import edu.softwarelab.starter.dto.ExecuteExternalTransfer;
import edu.softwarelab.starter.entity.SettlementStatus;
import edu.softwarelab.starter.entity.SettlementTransfer;
import edu.softwarelab.starter.entity.SettlementType;
import edu.softwarelab.starter.exception.ValidationException;
import edu.softwarelab.starter.repository.SettlementTransferRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class KafkaTransferIngestionServiceTest {

    private static final String VALID_IBAN = "IR430120000000000000000001";

    @Mock
    private SettlementTransferRepository repository;

    @Mock
    private ApplicationEventPublisher publisher;

    @InjectMocks
    private KafkaTransferIngestionService service;

    private ExecuteExternalTransfer validCommand(UUID txId, String settlementType) {
        ExecuteExternalTransfer cmd = new ExecuteExternalTransfer();
        cmd.setMessageId(UUID.randomUUID());
        cmd.setTransactionId(txId);
        cmd.setOperationId(UUID.randomUUID());
        cmd.setCorrelationId("corr-kafka-1");
        cmd.setOccurredAt(OffsetDateTime.now(ZoneOffset.UTC));
        ExecuteExternalTransfer.TransferData data = new ExecuteExternalTransfer.TransferData();
        data.setDestIban(VALID_IBAN);
        data.setAmount(2_500_000L);
        data.setCurrency("IRR");
        data.setSettlementType(settlementType);
        cmd.setData(data);
        return cmd;
    }

    @Test
    @DisplayName("پیام معتبر RTGS با وضعیت PENDING ذخیره و برای پردازش آنی ساتنا منتشر می‌شود")
    void validRtgsMessagePersistsPendingAndPublishesRtgsEvent() {
        UUID txId = UUID.randomUUID();
        when(repository.saveAndFlush(any(SettlementTransfer.class))).thenAnswer(inv -> inv.getArgument(0));

        SettlementTransfer saved = service.ingestFromKafka(validCommand(txId, "RTGS"), txId.toString());

        assertThat(saved.getId()).isEqualTo(txId);
        assertThat(saved.getStatus()).isEqualTo(SettlementStatus.PENDING);
        assertThat(saved.getSettlementType()).isEqualTo(SettlementType.RTGS);
        assertThat(saved.getDestinationIban()).isEqualTo(VALID_IBAN);
        assertThat(saved.getAmount()).isEqualTo(2_500_000L);
        verify(repository, times(1)).saveAndFlush(any(SettlementTransfer.class));
        verify(publisher, times(1)).publishEvent(new RtgsTransferPendingEvent(txId, "RTGS", "corr-kafka-1"));
    }

    @Test
    @DisplayName("پیام معتبر ACH با وضعیت PENDING ذخیره می‌شود و برای پردازش دسته‌ای پایا نگهداری می‌گردد")
    void validAchMessagePersistsPendingWithoutImmediateRtgsEvent() {
        UUID txId = UUID.randomUUID();
        ExecuteExternalTransfer cmd = validCommand(txId, null);
        cmd.setSettlementType(" ach ");
        when(repository.saveAndFlush(any(SettlementTransfer.class))).thenAnswer(inv -> inv.getArgument(0));

        SettlementTransfer saved = service.ingestFromKafka(cmd, txId.toString());

        assertThat(saved.getStatus()).isEqualTo(SettlementStatus.PENDING);
        assertThat(saved.getSettlementType()).isEqualTo(SettlementType.ACH);
        verify(repository, times(1)).saveAndFlush(any(SettlementTransfer.class));
        verifyNoInteractions(publisher);
    }

    @Test
    @DisplayName("پیام نامعتبر با فیلد ناقص یا نوع تسویه‌ی غیرمجاز در دیتابیس ذخیره نمی‌شود")
    void invalidMessagesAreRejectedWithoutPersisting() {
        UUID txId = UUID.randomUUID();

        ExecuteExternalTransfer missingType = validCommand(txId, null);
        assertThatThrownBy(() -> service.ingestFromKafka(missingType, txId.toString()))
                .isInstanceOf(ValidationException.class);

        ExecuteExternalTransfer badType = validCommand(txId, "CRYPTO");
        assertThatThrownBy(() -> service.ingestFromKafka(badType, txId.toString()))
                .isInstanceOf(ValidationException.class);

        ExecuteExternalTransfer badIban = validCommand(txId, "RTGS");
        badIban.getData().setDestIban("IR123");
        assertThatThrownBy(() -> service.ingestFromKafka(badIban, txId.toString()))
                .isInstanceOf(ValidationException.class);

        ExecuteExternalTransfer badAmount = validCommand(txId, "ACH");
        badAmount.getData().setAmount(0L);
        assertThatThrownBy(() -> service.ingestFromKafka(badAmount, txId.toString()))
                .isInstanceOf(ValidationException.class);

        ExecuteExternalTransfer keyMismatch = validCommand(txId, "RTGS");
        assertThatThrownBy(() -> service.ingestFromKafka(keyMismatch, UUID.randomUUID().toString()))
                .isInstanceOf(ValidationException.class);

        ExecuteExternalTransfer missingMessageId = validCommand(txId, "RTGS");
        missingMessageId.setMessageId(null);
        assertThatThrownBy(() -> service.ingestFromKafka(missingMessageId, txId.toString()))
                .isInstanceOf(ValidationException.class);

        verifyNoInteractions(repository);
        verifyNoInteractions(publisher);
    }
}
