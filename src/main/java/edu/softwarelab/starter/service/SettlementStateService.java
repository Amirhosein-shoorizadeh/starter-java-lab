package edu.softwarelab.starter.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.softwarelab.starter.dto.ExecuteExternalTransferResult;
import edu.softwarelab.starter.engine.SettlementDecision;
import edu.softwarelab.starter.entity.SettlementResultOutbox;
import edu.softwarelab.starter.entity.SettlementStatus;
import edu.softwarelab.starter.entity.SettlementTransfer;
import edu.softwarelab.starter.repository.SettlementResultOutboxRepository;
import edu.softwarelab.starter.repository.SettlementTransferRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.List;
import java.nio.charset.StandardCharsets;

/**
 * هر متد یک تراکنش کوتاه و مستقل DB است. REQUIRES_NEW مهم است چون این متدها ممکن است
 * در listener فاز AFTER_COMMIT فراخوانی شوند؛ در آن نقطه resource تراکنش commit‌شده
 * هنوز bind است و REQUIRED می‌تواند به تراکنش تمام‌شده ملحق شود.
 * این سرویس جدا از SettlementProcessingService است تا در زمان تصمیم موتور،
 * connection دیتابیس نگه داشته نشود.
 */
@Service
public class SettlementStateService {

    private static final int MAX_REASON_LENGTH = 255;

    public record Claim(UUID id, int attempt) {}

    private final SettlementTransferRepository repository;
    private final SettlementResultOutboxRepository outboxRepository;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public SettlementStateService(SettlementTransferRepository repository,
                                  SettlementResultOutboxRepository outboxRepository,
                                  JdbcTemplate jdbcTemplate,
                                  ObjectMapper objectMapper,
                                  Clock clock) {
        this.repository = repository;
        this.outboxRepository = outboxRepository;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    /** ACCEPTED → PROCESSING. true یعنی این فراخواننده برنده است. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean claim(UUID id, int previousAttempt) {
        return repository.claim(id, previousAttempt, OffsetDateTime.now(clock)) == 1;
    }

    /** Claim pending/accepted rows atomically so concurrent workers receive disjoint batches. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public List<Claim> claimPendingBatch(int limit) {
        if (limit < 1) return List.of();
        return jdbcTemplate.query("""
                WITH picked AS (
                    SELECT id FROM settlement_transfers
                    WHERE settlement_type IN ('RTGS', 'SATNA', 'PAYA', 'ACH')
                      AND status IN ('PENDING', 'ACCEPTED')
                    ORDER BY created_at, id
                    LIMIT ? FOR UPDATE SKIP LOCKED
                )
                UPDATE settlement_transfers AS transfer
                   SET status = ?, processing_started_at = ?, attempt_count = transfer.attempt_count + 1
                  FROM picked
                 WHERE transfer.id = picked.id
                RETURNING transfer.id, transfer.attempt_count
                """, (rs, rowNum) -> new Claim(rs.getObject(1, UUID.class), rs.getInt(2)),
                limit, SettlementStatus.PROCESSING, OffsetDateTime.now(clock));
    }

    /** PROCESSING → SETTLED یا FAILED. false یعنی قبلاً نهایی شده و چیزی نوشته نشد. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean finalizeTransfer(UUID id, int attempt, SettlementDecision decision) {
        String status = decision.outcome() == SettlementDecision.Outcome.SETTLED
                ? SettlementStatus.SETTLED
                : SettlementStatus.FAILED;
        int updated = repository.finalizeTransfer(
                id, attempt, status, OffsetDateTime.now(clock),
                decision.failureCode(), truncate(decision.failureReason()));
        if (updated != 1) {
            return false;
        }
        SettlementTransfer transfer = repository.findById(id).orElseThrow();
        outboxRepository.save(toOutbox(transfer));
        return true;
    }

    /** PROCESSING → ACCEPTED برای تلاش بعدی. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean release(UUID id, int attempt) {
        return repository.release(id, attempt) == 1;
    }

    /** PROCESSINGهای قدیمی‌تر از timeout را به ACCEPTED برمی‌گرداند. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int recoverStuck(Duration timeout) {
        return repository.releaseStuck(OffsetDateTime.now(clock).minus(timeout));
    }

    private static String truncate(String s) {
        if (s == null || s.length() <= MAX_REASON_LENGTH) {
            return s;
        }
        return s.substring(0, MAX_REASON_LENGTH);
    }

    private SettlementResultOutbox toOutbox(SettlementTransfer transfer) {
        ExecuteExternalTransferResult result = new ExecuteExternalTransferResult();
        UUID messageId = UUID.nameUUIDFromBytes(("settlement-result:" + transfer.getId())
                .getBytes(StandardCharsets.UTF_8));
        result.setMessageId(messageId);
        result.setTransactionId(transfer.getId());
        result.setCorrelationId(transfer.getCorrelationId());
        result.setCausationId(transfer.getCausationId());
        result.setOccurredAt(transfer.getSettledAt());
        result.setOperationId(parseUuid(transfer.getIdempotencyKey()));
        result.setOutcome(SettlementStatus.SETTLED.equals(transfer.getStatus()) ? "APPLIED" : "REJECTED");

        ExecuteExternalTransferResult.ResultData data = new ExecuteExternalTransferResult.ResultData();
        data.setDestIban(transfer.getDestinationIban());
        data.setAmount(transfer.getAmount());
        data.setCurrency(transfer.getCurrency());
        data.setExternalReference(transfer.getId().toString());
        data.setStatus(transfer.getStatus());
        data.setUpdatedAt(transfer.getSettledAt());
        result.setData(data);
        if (SettlementStatus.FAILED.equals(transfer.getStatus())) {
            ExecuteExternalTransferResult.OperationError error = new ExecuteExternalTransferResult.OperationError();
            error.setCode(transfer.getFailureCode());
            error.setRetryable(false);
            error.setPublicMessage(transfer.getFailureReason());
            result.setError(error);
        }

        SettlementResultOutbox outbox = new SettlementResultOutbox();
        outbox.setId(messageId);
        outbox.setTransferId(transfer.getId());
        try {
            outbox.setPayload(objectMapper.writeValueAsString(result));
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Could not serialize settlement result outbox event", error);
        }
        return outbox;
    }

    private static UUID parseUuid(String value) {
        try {
            return value == null ? null : UUID.fromString(value);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }
}
