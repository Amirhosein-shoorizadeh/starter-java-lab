package edu.softwarelab.starter.service;

import edu.softwarelab.starter.dto.ExecuteExternalTransfer;
import edu.softwarelab.starter.entity.SettlementStatus;
import edu.softwarelab.starter.entity.SettlementTransfer;
import edu.softwarelab.starter.entity.SettlementType;
import edu.softwarelab.starter.exception.ValidationException;
import edu.softwarelab.starter.repository.SettlementTransferRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * دریافت، اعتبارسنجی و ثبت پایدار و idempotent درخواست انتقال بیرونی از Kafka با وضعیت PENDING.
 * تکراری‌ها بدون بازنویسی وضعیت یا تاریخ تسویه‌ی رکورد موجود نادیده گرفته می‌شوند.
 */
@Service
public class KafkaTransferIngestionService {

    private static final Logger log = LoggerFactory.getLogger(KafkaTransferIngestionService.class);
    private static final Pattern IRANIAN_IBAN = Pattern.compile("^IR[0-9]{24}$");
    private static final Set<String> SUPPORTED_TYPES = Set.of(
            SettlementType.RTGS,
            SettlementType.SATNA,
            SettlementType.ACH,
            SettlementType.PAYA
    );

    private final SettlementTransferRepository repository;
    private final JdbcTemplate jdbcTemplate;
    private final String defaultSettlementType;

    public KafkaTransferIngestionService(
            SettlementTransferRepository repository,
            JdbcTemplate jdbcTemplate,
            @Value("${settlement.default-type:RTGS}") String defaultSettlementType) {
        this.repository = repository;
        this.jdbcTemplate = jdbcTemplate;
        this.defaultSettlementType = defaultSettlementType != null
                ? defaultSettlementType.trim().toUpperCase(Locale.ROOT)
                : SettlementType.RTGS;
    }

    @Transactional
    public SettlementTransfer ingestFromKafka(ExecuteExternalTransfer command, String recordKey) {
        String normalizedType = validateAndNormalizeType(command, recordKey);

        UUID transactionId = command.getTransactionId();
        String idempotencyKey = command.getOperationId() != null
                ? command.getOperationId().toString()
                : transactionId.toString();

        int inserted = jdbcTemplate.update("""
                INSERT INTO settlement_transfers
                    (id, idempotency_key, correlation_id, causation_id, source_iban,
                     destination_iban, amount, currency, settlement_type, status)
                VALUES (?, ?, ?, ?, NULL, ?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """,
                transactionId,
                idempotencyKey,
                command.getCorrelationId(),
                command.getMessageId(),
                command.getData().getDestIban(),
                command.getData().getAmount(),
                command.getData().getCurrency(),
                normalizedType,
                SettlementStatus.PENDING);

        if (inserted == 0) {
            SettlementTransfer existing = repository.findById(transactionId)
                    .or(() -> repository.findByIdempotencyKey(idempotencyKey))
                    .orElseThrow(() -> new IllegalStateException(
                            "Duplicate transfer conflict without matching row: transaction_id=" + transactionId));
            log.info("Ignored duplicate Kafka transfer without overwriting existing row: transaction_id={}, status={}",
                    existing.getId(), existing.getStatus());
            return existing;
        }

        SettlementTransfer persisted = repository.findById(transactionId)
                .orElseThrow(() -> new IllegalStateException("Inserted transfer missing: " + transactionId));

        log.info("Persisted PENDING {} transfer from Kafka: transaction_id={}",
                normalizedType, persisted.getId());
        return persisted;
    }

    public String validateAndNormalizeType(ExecuteExternalTransfer command, String recordKey) {
        if (command == null) {
            throw new ValidationException("body", "Transfer command payload is required");
        }
        if (command.getMessageId() == null) {
            throw new ValidationException("message_id", "message_id is required");
        }
        if (command.getTransactionId() == null) {
            throw new ValidationException("transaction_id", "transaction_id is required");
        }
        if (recordKey != null && !recordKey.isBlank()
                && !recordKey.trim().equals(command.getTransactionId().toString())) {
            throw new ValidationException("record_key", "Kafka record key must match transaction_id");
        }
        if (command.getCorrelationId() == null || command.getCorrelationId().isBlank()) {
            throw new ValidationException("correlation_id", "correlation_id is required");
        }
        if (command.getData() == null) {
            throw new ValidationException("data", "data object is required");
        }
        String destIban = command.getData().getDestIban();
        if (destIban == null || !IRANIAN_IBAN.matcher(destIban).matches()) {
            throw new ValidationException("data.dest_iban", "dest_iban must match ^IR[0-9]{24}$");
        }
        Long amount = command.getData().getAmount();
        if (amount == null || amount <= 0) {
            throw new ValidationException("data.amount", "amount must be a positive integer");
        }
        String currency = command.getData().getCurrency();
        if (currency == null || !"IRR".equals(currency)) {
            throw new ValidationException("data.currency", "currency must be IRR");
        }

        String rawType = command.resolveSettlementType();
        if (rawType == null || rawType.isBlank()) {
            return defaultSettlementType;
        }
        String normalizedType = rawType.trim().toUpperCase(Locale.ROOT);
        if (!SUPPORTED_TYPES.contains(normalizedType)) {
            throw new ValidationException("settlement_type", "Unsupported settlement_type: " + rawType);
        }
        return normalizedType;
    }
}
