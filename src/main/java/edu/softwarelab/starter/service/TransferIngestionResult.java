package edu.softwarelab.starter.service;

import edu.softwarelab.starter.entity.SettlementTransfer;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * نتیجه‌ی پذیرش تکرارناپذیر (Idempotent) درخواست انتقال.
 */
public record TransferIngestionResult(
        UUID transactionId,
        String idempotencyKey,
        Outcome outcome,
        String status,
        String failureCode,
        String failureReason,
        OffsetDateTime settledAt
) {

    public enum Outcome {
        CREATED,
        DUPLICATE_PENDING,
        DUPLICATE_FINALIZED
    }

    public boolean isDuplicate() {
        return outcome != Outcome.CREATED;
    }

    public static TransferIngestionResult created(SettlementTransfer transfer) {
        return new TransferIngestionResult(
                transfer.getId(),
                transfer.getIdempotencyKey(),
                Outcome.CREATED,
                transfer.getStatus(),
                transfer.getFailureCode(),
                transfer.getFailureReason(),
                transfer.getSettledAt()
        );
    }

    public static TransferIngestionResult duplicatePending(SettlementTransfer existing) {
        return new TransferIngestionResult(
                existing.getId(),
                existing.getIdempotencyKey(),
                Outcome.DUPLICATE_PENDING,
                existing.getStatus(),
                existing.getFailureCode(),
                existing.getFailureReason(),
                existing.getSettledAt()
        );
    }

    public static TransferIngestionResult duplicateFinalized(SettlementTransfer existing) {
        return new TransferIngestionResult(
                existing.getId(),
                existing.getIdempotencyKey(),
                Outcome.DUPLICATE_FINALIZED,
                existing.getStatus(),
                existing.getFailureCode(),
                existing.getFailureReason(),
                existing.getSettledAt()
        );
    }
}
