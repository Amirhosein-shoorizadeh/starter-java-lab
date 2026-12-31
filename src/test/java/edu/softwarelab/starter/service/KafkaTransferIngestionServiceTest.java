package edu.softwarelab.starter.service;

import edu.softwarelab.starter.dto.ExecuteExternalTransfer;
import edu.softwarelab.starter.entity.SettlementStatus;
import edu.softwarelab.starter.entity.SettlementTransfer;
import edu.softwarelab.starter.entity.SettlementType;
import edu.softwarelab.starter.exception.ValidationException;
import edu.softwarelab.starter.repository.SettlementTransferRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class KafkaTransferIngestionServiceTest {

    private static final String VALID_IBAN = "IR430120000000000000000001";

    @Mock
    private SettlementTransferRepository repository;

    @Mock
    private JdbcTemplate jdbcTemplate;

    private KafkaTransferIngestionService service;

    @BeforeEach
    void setUp() {
        service = new KafkaTransferIngestionService(repository, jdbcTemplate, "RTGS");
    }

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

    private SettlementTransfer row(UUID txId, String type, String status) {
        SettlementTransfer t = new SettlementTransfer();
        t.setId(txId);
        t.setSettlementType(type);
        t.setStatus(status);
        t.setDestinationIban(VALID_IBAN);
        t.setAmount(2_500_000L);
        t.setCurrency("IRR");
        return t;
    }

    @Test
    @DisplayName("پیام بدون settlement_type به پیش‌فرض RTGS نگاشت و با PENDING ثبت می‌شود")
    void missingSettlementTypeDefaultsToRtgs() {
        UUID txId = UUID.randomUUID();
        when(jdbcTemplate.update(anyString(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(1);
        when(repository.findById(txId)).thenReturn(Optional.of(row(txId, SettlementType.RTGS, SettlementStatus.PENDING)));

        SettlementTransfer saved = service.ingestFromKafka(validCommand(txId, null), txId.toString());

        assertThat(saved.getId()).isEqualTo(txId);
        assertThat(saved.getStatus()).isEqualTo(SettlementStatus.PENDING);
        assertThat(saved.getSettlementType()).isEqualTo(SettlementType.RTGS);
    }

    @Test
    @DisplayName("پیام تکراری رکورد SETTLED موجود را بازنویسی نمی‌کند")
    void duplicateMessagePreservesExistingSettledTransfer() {
        UUID txId = UUID.randomUUID();
        SettlementTransfer settled = row(txId, SettlementType.RTGS, SettlementStatus.SETTLED);
        settled.setSettledAt(OffsetDateTime.now(ZoneOffset.UTC));

        when(jdbcTemplate.update(anyString(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(0);
        when(repository.findById(txId)).thenReturn(Optional.of(settled));

        SettlementTransfer result = service.ingestFromKafka(validCommand(txId, "RTGS"), txId.toString());

        assertThat(result.getStatus()).isEqualTo(SettlementStatus.SETTLED);
        assertThat(result.getSettledAt()).isNotNull();
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("پیام نامعتبر در دیتابیس ذخیره نمی‌شود")
    void invalidMessagesAreRejectedWithoutPersisting() {
        UUID txId = UUID.randomUUID();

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

        verifyNoInteractions(jdbcTemplate);
        verifyNoInteractions(repository);
    }
}
