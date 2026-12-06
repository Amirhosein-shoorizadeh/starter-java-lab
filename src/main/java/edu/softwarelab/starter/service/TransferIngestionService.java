package edu.softwarelab.starter.service;

import edu.softwarelab.starter.dto.ExecuteExternalTransfer;
import edu.softwarelab.starter.entity.SettlementStatus;
import edu.softwarelab.starter.entity.SettlementTransfer;
import edu.softwarelab.starter.exception.IdempotencyConflictException;
import edu.softwarelab.starter.exception.ValidationException;
import edu.softwarelab.starter.repository.SettlementTransferRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * ثبت پایدار و تکرارناپذیر تراکنش ورودی. پردازش تسویه فقط برای ثبت اول و بعد از commit شروع می‌شود.
 */
@Service
public class TransferIngestionService {

    private static final Logger log = LoggerFactory.getLogger(TransferIngestionService.class);

    private final TransferRegistrationTxService registrationTxService;
    private final String defaultSettlementType;

    @Autowired
    public TransferIngestionService(
            TransferRegistrationTxService registrationTxService,
            @Value("${settlement.default-type:RTGS}") String defaultSettlementType) {
        this.registrationTxService = registrationTxService;
        this.defaultSettlementType = defaultSettlementType;
    }

    public TransferIngestionService(
            SettlementTransferRepository repository,
            ApplicationEventPublisher publisher,
            String defaultSettlementType) {
        this(new TransferRegistrationTxService(repository, publisher), defaultSettlementType);
    }

    /**
     * @return شناسه‌ی تراکنش (همان transaction_id پیام). تکراری‌های هم‌محتوا دوباره ثبت یا پردازش نمی‌شوند.
     */
    public UUID accept(ExecuteExternalTransfer command) {
        return acceptIdempotently(command).transactionId();
    }

    /**
     * بررسی تکرارناپذیری بر اساس کلید یکتا و محتوای درخواست، با محافظت در برابر دریافت هم‌زمان.
     */
    public TransferIngestionResult acceptIdempotently(ExecuteExternalTransfer command) {
        validate(command);

        UUID transactionId = command.getTransactionId();
        String idempotencyKey = resolveIdempotencyKey(command);
        String correlationId = resolveCorrelationId(command, transactionId);
        String destIban = command.getData().getDestIban();
        Long amount = command.getData().getAmount();
        String currency = command.getData().getCurrency() != null ? command.getData().getCurrency() : "IRR";
        String settlementType = defaultSettlementType;
        String requestHash = TransferRequestFingerprint.computeHash(
                transactionId, destIban, amount, currency, settlementType);

        Optional<TransferIngestionResult> existing = findAndValidateExisting(
                transactionId, idempotencyKey, destIban, amount, currency,
                settlementType, requestHash, correlationId);
        if (existing.isPresent()) {
            return existing.get();
        }

        SettlementTransfer transfer = buildTransfer(
                transactionId, idempotencyKey, correlationId, requestHash,
                destIban, amount, currency, settlementType);

        try {
            SettlementTransfer saved = registrationTxService.registerNew(transfer);
            return TransferIngestionResult.created(saved);
        } catch (DataIntegrityViolationException ex) {
            log.info("Concurrent transfer ingestion detected: transaction_id={}, idempotency_key={}",
                    transactionId, idempotencyKey);
            return findAndValidateExisting(
                    transactionId, idempotencyKey, destIban, amount, currency,
                    settlementType, requestHash, correlationId)
                    .orElseThrow(() -> ex);
        }
    }

    private Optional<TransferIngestionResult> findAndValidateExisting(
            UUID transactionId,
            String idempotencyKey,
            String destIban,
            Long amount,
            String currency,
            String settlementType,
            String requestHash,
            String correlationId) {

        Optional<SettlementTransfer> byKey = registrationTxService.findByIdempotencyKey(idempotencyKey);
        if (byKey.isPresent()) {
            SettlementTransfer existing = byKey.get();
            if (!TransferRequestFingerprint.matches(
                    existing, transactionId, destIban, amount, currency, settlementType, requestHash)) {
                log.warn("Idempotency key reused with conflicting payload: key={}, existing_tx={}, incoming_tx={}",
                        idempotencyKey, existing.getId(), transactionId);
                throw IdempotencyConflictException.keyReused(
                        idempotencyKey,
                        transactionId,
                        correlationId,
                        "Idempotency key '" + idempotencyKey + "' was already used with different transfer content");
            }
            return Optional.of(toDuplicateResult(existing));
        }

        Optional<SettlementTransfer> byId = registrationTxService.findById(transactionId);
        if (byId.isPresent()) {
            SettlementTransfer existing = byId.get();
            if (!Objects.equals(existing.getIdempotencyKey(), idempotencyKey)) {
                log.warn("Transaction ID conflict with different idempotency key: tx={}, existing_key={}, incoming_key={}",
                        transactionId, existing.getIdempotencyKey(), idempotencyKey);
                throw IdempotencyConflictException.transactionConflict(
                        idempotencyKey,
                        transactionId,
                        correlationId,
                        "Transaction '" + transactionId + "' already exists with a different idempotency key");
            }
            if (!TransferRequestFingerprint.matches(
                    existing, transactionId, destIban, amount, currency, settlementType, requestHash)) {
                log.warn("Transaction ID reused with conflicting payload: tx={}, key={}", transactionId, idempotencyKey);
                throw IdempotencyConflictException.keyReused(
                        idempotencyKey,
                        transactionId,
                        correlationId,
                        "Transaction '" + transactionId + "' was already registered with different transfer content");
            }
            return Optional.of(toDuplicateResult(existing));
        }

        return Optional.empty();
    }

    private static TransferIngestionResult toDuplicateResult(SettlementTransfer existing) {
        if (SettlementStatus.isFinalized(existing.getStatus())) {
            log.info("Duplicate command for finalized transfer preserved: transaction_id={}, key={}, status={}",
                    existing.getId(), existing.getIdempotencyKey(), existing.getStatus());
            return TransferIngestionResult.duplicateFinalized(existing);
        }
        log.info("Duplicate command for in-progress transfer ignored: transaction_id={}, key={}, status={}",
                existing.getId(), existing.getIdempotencyKey(), existing.getStatus());
        return TransferIngestionResult.duplicatePending(existing);
    }

    private static String resolveIdempotencyKey(ExecuteExternalTransfer command) {
        if (command.getOperationId() != null) {
            return command.getOperationId().toString();
        }
        return command.getTransactionId().toString();
    }

    private static String resolveCorrelationId(ExecuteExternalTransfer command, UUID transactionId) {
        if (command.getCorrelationId() != null && !command.getCorrelationId().isBlank()) {
            return command.getCorrelationId();
        }
        return transactionId.toString();
    }

    private static SettlementTransfer buildTransfer(
            UUID transactionId,
            String idempotencyKey,
            String correlationId,
            String requestHash,
            String destIban,
            Long amount,
            String currency,
            String settlementType) {
        SettlementTransfer transfer = new SettlementTransfer();
        transfer.setId(transactionId);
        transfer.setIdempotencyKey(idempotencyKey);
        transfer.setRequestHash(requestHash);
        transfer.setCorrelationId(correlationId);
        transfer.setSourceIban(null);
        transfer.setDestinationIban(destIban);
        transfer.setAmount(amount);
        transfer.setCurrency(currency);
        transfer.setSettlementType(settlementType);
        transfer.setStatus(SettlementStatus.ACCEPTED);
        return transfer;
    }

    private static void validate(ExecuteExternalTransfer c) {
        if (c == null) {
            throw new ValidationException("body", "Command is required");
        }
        if (c.getTransactionId() == null) {
            throw new ValidationException("transaction_id", "transaction_id is required");
        }
        if (c.getData() == null) {
            throw new ValidationException("data", "data is required");
        }
        if (c.getData().getDestIban() == null || c.getData().getDestIban().isBlank()) {
            throw new ValidationException("data.dest_iban", "dest_iban is required");
        }
        if (c.getData().getDestIban().length() > 26) {
            throw new ValidationException("data.dest_iban", "dest_iban must be at most 26 characters");
        }
        if (c.getData().getAmount() == null || c.getData().getAmount() <= 0) {
            throw new ValidationException("data.amount", "amount must be a positive integer");
        }
        if (c.getData().getCurrency() != null && !"IRR".equals(c.getData().getCurrency())) {
            throw new ValidationException("data.currency", "only IRR is supported");
        }
    }
}
