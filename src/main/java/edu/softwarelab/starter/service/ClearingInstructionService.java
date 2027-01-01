package edu.softwarelab.starter.service;

import edu.softwarelab.starter.dto.ClearingInstructionRequest;
import edu.softwarelab.starter.entity.SettlementStatus;
import edu.softwarelab.starter.entity.SettlementTransfer;
import edu.softwarelab.starter.exception.ConflictException;
import edu.softwarelab.starter.exception.ValidationException;
import edu.softwarelab.starter.repository.SettlementTransferRepository;
import edu.softwarelab.starter.validation.Iban;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/** PostgreSQL-backed, cross-instance acceptance for S5 clearing instructions. */
@Service
public class ClearingInstructionService {

    private final JdbcTemplate jdbc;
    private final SettlementTransferRepository transfers;
    private final String defaultSettlementType;
    private final TransactionTemplate transaction;

    public ClearingInstructionService(JdbcTemplate jdbc,
                                      SettlementTransferRepository transfers,
                                      PlatformTransactionManager transactionManager,
                                      @Value("${settlement.default-type:RTGS}") String defaultSettlementType) {
        this.jdbc = jdbc;
        this.transfers = transfers;
        this.defaultSettlementType = defaultSettlementType;
        this.transaction = new TransactionTemplate(transactionManager);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public UUID create(ClearingInstructionRequest request, String idempotencyKey) {
        return create(request, idempotencyKey, null);
    }

    public UUID create(ClearingInstructionRequest request, String idempotencyKey, String correlationId) {
        validate(request, idempotencyKey, correlationId);
        for (int attempt = 1; ; attempt++) {
            try {
                return transaction.execute(status -> createInTransaction(request, idempotencyKey, correlationId));
            } catch (RuntimeException exception) {
                String sqlState = findSqlState(exception);
                if (!"40001".equals(sqlState) && !"40P01".equals(sqlState)) throw exception;
                if (attempt == 3) {
                    throw new ConflictException("Concurrent database conflict; retry this instruction.");
                }
                try {
                    Thread.sleep(ThreadLocalRandom.current().nextLong(10L, 40L * attempt));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new ConflictException("The instruction could not be completed; retry it.");
                }
            }
        }
    }

    private UUID createInTransaction(ClearingInstructionRequest request, String idempotencyKey, String correlationId) {
        UUID transferId = request.transferId();
        String currency = request.currency() == null || request.currency().isBlank() ? "IRR" : request.currency();
        String resolvedCorrelationId = resolveCorrelationId(correlationId, transferId);
        int inserted = jdbc.update("""
                INSERT INTO settlement_transfers
                    (id, idempotency_key, correlation_id, causation_id, source_iban,
                     destination_iban, amount, currency, settlement_type, status)
                VALUES (?, ?, ?, NULL, NULL, ?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """,
                transferId, idempotencyKey, resolvedCorrelationId, request.destinationIban(),
                request.amount(), currency, defaultSettlementType, SettlementStatus.ACCEPTED);
        if (inserted == 1) return transferId;

        SettlementTransfer existing = transfers.findById(transferId).orElse(null);
        if (existing != null) {
            if (!sameRequest(existing, request, currency)) {
                throw new ConflictException("این شناسهٔ دستور قبلاً با اطلاعات متفاوت ثبت شده است.");
            }
            SettlementTransfer keyOwner = transfers.findByIdempotencyKey(idempotencyKey).orElse(null);
            if (keyOwner == null || keyOwner.getId().equals(transferId)) return existing.getId();
            throw new ConflictException("این کلید ثبت تکراری قبلاً برای دستور دیگری استفاده شده است.");
        }

        SettlementTransfer keyOwner = transfers.findByIdempotencyKey(idempotencyKey).orElse(null);
        if (keyOwner != null) {
            throw new ConflictException("این کلید ثبت تکراری قبلاً برای دستور دیگری استفاده شده است.");
        }
        throw new ConflictException("این دستور با یک محدودیت ثبت موجود تعارض دارد.");
    }

    private static String resolveCorrelationId(String raw, UUID transferId) {
        return (raw == null || raw.isEmpty()) ? transferId.toString() : raw;
    }

    private static boolean sameRequest(SettlementTransfer existing,
                                       ClearingInstructionRequest request, String currency) {
        return existing.getAmount().equals(request.amount())
                && currency.equals(existing.getCurrency())
                && request.destinationIban().equals(existing.getDestinationIban());
    }

    private static void validate(ClearingInstructionRequest request, String key, String correlationId) {
        if (request == null || request.transferId() == null) {
            throw new ValidationException("transfer_id", "transfer_id is required");
        }
        if (key == null || key.isBlank() || key.length() > 255) {
            throw new ValidationException("Idempotency-Key", "Idempotency-Key is required and must be at most 255 characters");
        }
        if (correlationId != null && !correlationId.isEmpty()) {
            if (correlationId.isBlank() || correlationId.length() > 100 || hasControlChars(correlationId)) {
                throw new ValidationException("X-Correlation-ID",
                        "X-Correlation-ID must not be blank, contain control characters, or exceed 100 characters");
            }
        }
        if (!Iban.isValid(request.destinationIban())) {
            throw new ValidationException("dest_iban", "شماره شبای مقصد باید با IR شروع شود و پس از آن ۲۴ رقم داشته باشد.");
        }
        if (request.amount() == null || request.amount() <= 0) {
            throw new ValidationException("amount", "amount must be a positive integer");
        }
        if (request.currency() != null && !request.currency().isBlank() && !"IRR".equals(request.currency())) {
            throw new ValidationException("currency", "only IRR is supported");
        }
    }

    private static boolean hasControlChars(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    private static String findSqlState(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sqlException) return sqlException.getSQLState();
        }
        return null;
    }
}
