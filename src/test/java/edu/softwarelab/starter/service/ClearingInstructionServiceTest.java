package edu.softwarelab.starter.service;

import edu.softwarelab.starter.dto.ClearingInstructionRequest;
import edu.softwarelab.starter.exception.ValidationException;
import edu.softwarelab.starter.repository.SettlementTransferRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ClearingInstructionServiceTest {

    private static final String VALID_IBAN = "IR430120000000000000000001";

    @Mock
    private JdbcTemplate jdbc;

    @Mock
    private SettlementTransferRepository transfers;

    @Mock
    private PlatformTransactionManager transactionManager;

    private ClearingInstructionService service;

    @BeforeEach
    void setUp() {
        lenient().when(transactionManager.getTransaction(any(TransactionDefinition.class)))
                .thenReturn(new SimpleTransactionStatus());
        service = new ClearingInstructionService(jdbc, transfers, transactionManager, "RTGS");
    }

    @Test
    void preservesIncomingCorrelationIdUnchanged() {
        UUID id = UUID.randomUUID();
        String rawCorrelationId = "  corr-unchanged-123  ";
        ClearingInstructionRequest req = new ClearingInstructionRequest(id, VALID_IBAN, 1000L, "IRR");
        when(jdbc.update(anyString(), eq(id), eq("idem-1"), eq(rawCorrelationId),
                eq(VALID_IBAN), eq(1000L), eq("IRR"), eq("RTGS"), eq("ACCEPTED")))
                .thenReturn(1);

        UUID result = service.create(req, "idem-1", rawCorrelationId);

        assertThat(result).isEqualTo(id);
        verify(jdbc).update(anyString(), eq(id), eq("idem-1"), eq(rawCorrelationId),
                eq(VALID_IBAN), eq(1000L), eq("IRR"), eq("RTGS"), eq("ACCEPTED"));
    }

    @Test
    void rejectsOversizedOrControlCharCorrelationId() {
        UUID id = UUID.randomUUID();
        ClearingInstructionRequest req = new ClearingInstructionRequest(id, VALID_IBAN, 1000L, "IRR");

        assertThatThrownBy(() -> service.create(req, "idem-2", "a".repeat(101)))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> service.create(req, "idem-3", "bad\ncorr"))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> service.create(req, "idem-4", "   "))
                .isInstanceOf(ValidationException.class);

        verifyNoInteractions(jdbc);
    }
}
