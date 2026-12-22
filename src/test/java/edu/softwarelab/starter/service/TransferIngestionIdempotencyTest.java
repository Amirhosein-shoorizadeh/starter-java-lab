package edu.softwarelab.starter.service;

import edu.softwarelab.starter.dto.ExecuteExternalTransfer;
import edu.softwarelab.starter.entity.SettlementStatus;
import edu.softwarelab.starter.entity.SettlementTransfer;
import edu.softwarelab.starter.exception.IdempotencyConflictException;
import edu.softwarelab.starter.repository.SettlementTransferRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TransferIngestionIdempotencyTest {

    private static final String IBAN = "IR430120000000000000000001";

    @Mock
    private SettlementTransferRepository repository;

    @Mock
    private ApplicationEventPublisher publisher;

    private ExecuteExternalTransfer command(UUID txId, UUID opId, String destIban, long amount) {
        ExecuteExternalTransfer cmd = new ExecuteExternalTransfer();
        cmd.setMessageId(UUID.randomUUID());
        cmd.setTransactionId(txId);
        cmd.setOperationId(opId);
        cmd.setCorrelationId("corr-123");
        cmd.setOccurredAt(OffsetDateTime.now(ZoneOffset.UTC));
        ExecuteExternalTransfer.TransferData data = new ExecuteExternalTransfer.TransferData();
        data.setDestIban(destIban);
        data.setAmount(amount);
        data.setCurrency("IRR");
        cmd.setData(data);
        return cmd;
    }

    private TransferIngestionService service() {
        return new TransferIngestionService(repository, publisher, "RTGS");
    }

    private SettlementTransfer storedTransfer(UUID txId, String key, String status, long amount) {
        SettlementTransfer t = new SettlementTransfer();
        t.setId(txId);
        t.setIdempotencyKey(key);
        t.setCorrelationId("corr-123");
        t.setDestinationIban(IBAN);
        t.setAmount(amount);
        t.setCurrency("IRR");
        t.setSettlementType("RTGS");
        t.setStatus(status);
        t.setRequestHash(TransferRequestFingerprint.computeHash(txId, IBAN, amount, "IRR", "RTGS"));
        return t;
    }

    @Test
    @DisplayName("درخواست جدید ثبت می‌شود، requestHash ذخیره می‌گردد و رویداد پردازش منتشر می‌شود")
    void firstRequestRegistersTransferAndPublishesEvent() {
        UUID txId = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        when(repository.findByIdempotencyKey(opId.toString())).thenReturn(Optional.empty());
        when(repository.findById(txId)).thenReturn(Optional.empty());
        when(repository.saveAndFlush(any(SettlementTransfer.class))).thenAnswer(inv -> inv.getArgument(0));

        TransferIngestionResult result = service().acceptIdempotently(command(txId, opId, IBAN, 2_500_000L));

        assertThat(result.outcome()).isEqualTo(TransferIngestionResult.Outcome.CREATED);
        assertThat(result.isDuplicate()).isFalse();
        assertThat(result.transactionId()).isEqualTo(txId);
        assertThat(result.idempotencyKey()).isEqualTo(opId.toString());
        verify(repository, times(1)).saveAndFlush(argThat(t ->
                t.getRequestHash() != null && t.getRequestHash().length() == 64));
        verify(publisher, times(1)).publishEvent(new TransferAcceptedEvent(txId, "RTGS"));
    }

    @Test
    @DisplayName("تکرار پیام با همان کلید و محتوا برای تراکنش PENDING اجرای مجدد موتور را آغاز نمی‌کند")
    void duplicateForPendingTransferDoesNotSaveOrStartSettlement() {
        UUID txId = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        SettlementTransfer pending = storedTransfer(txId, opId.toString(), SettlementStatus.PENDING, 2_500_000L);
        when(repository.findByIdempotencyKey(opId.toString())).thenReturn(Optional.of(pending));

        ExecuteExternalTransfer retry = command(txId, opId, IBAN, 2_500_000L);
        retry.setMessageId(UUID.randomUUID());
        retry.setOccurredAt(OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(5));

        TransferIngestionResult result = service().acceptIdempotently(retry);

        assertThat(result.outcome()).isEqualTo(TransferIngestionResult.Outcome.DUPLICATE_PENDING);
        assertThat(result.status()).isEqualTo(SettlementStatus.PENDING);
        assertThat(result.isDuplicate()).isTrue();
        verify(repository, never()).saveAndFlush(any());
        verify(repository, never()).save(any());
        verifyNoInteractions(publisher);
    }

    @Test
    @DisplayName("تکرار پیام برای تراکنش نهایی‌شده وضعیت و نتیجه‌ی قبلی را حفظ می‌کند")
    void duplicateForFinalizedTransferPreservesStatusAndFailureDetails() {
        UUID txId = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        OffsetDateTime settledAt = OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(2);
        SettlementTransfer failed = storedTransfer(txId, opId.toString(), SettlementStatus.FAILED, 2_500_000L);
        failed.setFailureCode("DESTINATION_BANK_REJECTED");
        failed.setFailureReason("Rejected by destination bank");
        failed.setSettledAt(settledAt);
        when(repository.findByIdempotencyKey(opId.toString())).thenReturn(Optional.of(failed));

        TransferIngestionResult result = service().acceptIdempotently(command(txId, opId, IBAN, 2_500_000L));

        assertThat(result.outcome()).isEqualTo(TransferIngestionResult.Outcome.DUPLICATE_FINALIZED);
        assertThat(result.status()).isEqualTo(SettlementStatus.FAILED);
        assertThat(result.failureCode()).isEqualTo("DESTINATION_BANK_REJECTED");
        assertThat(result.failureReason()).isEqualTo("Rejected by destination bank");
        assertThat(result.settledAt()).isEqualTo(settledAt);
        verify(repository, never()).saveAndFlush(any());
        verifyNoInteractions(publisher);
    }

    @Test
    @DisplayName("استفاده‌ی مجدد از کلید یکتا با محتوای متفاوت خطای قراردادی IDEMPOTENCY_KEY_REUSED برمی‌گرداند")
    void sameIdempotencyKeyWithDifferentPayloadThrowsKeyReused() {
        UUID txId = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        SettlementTransfer existing = storedTransfer(txId, opId.toString(), SettlementStatus.SETTLED, 2_500_000L);
        when(repository.findByIdempotencyKey(opId.toString())).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> service().acceptIdempotently(command(txId, opId, IBAN, 9_999_999L)))
                .isInstanceOf(IdempotencyConflictException.class)
                .satisfies(ex -> {
                    IdempotencyConflictException conflict = (IdempotencyConflictException) ex;
                    assertThat(conflict.getCode()).isEqualTo(IdempotencyConflictException.CODE_KEY_REUSED);
                });

        verify(repository, never()).saveAndFlush(any());
        verifyNoInteractions(publisher);
    }

    @Test
    @DisplayName("ارسال transaction_id تکراری با کلید یکتای متفاوت خطای TRANSACTION_ID_CONFLICT برمی‌گرداند")
    void sameTransactionIdWithDifferentKeyThrowsTransactionConflict() {
        UUID txId = UUID.randomUUID();
        UUID originalOpId = UUID.randomUUID();
        UUID newOpId = UUID.randomUUID();
        SettlementTransfer existing = storedTransfer(txId, originalOpId.toString(), SettlementStatus.ACCEPTED, 2_500_000L);
        when(repository.findByIdempotencyKey(newOpId.toString())).thenReturn(Optional.empty());
        when(repository.findById(txId)).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> service().acceptIdempotently(command(txId, newOpId, IBAN, 2_500_000L)))
                .isInstanceOf(IdempotencyConflictException.class)
                .satisfies(ex -> {
                    IdempotencyConflictException conflict = (IdempotencyConflictException) ex;
                    assertThat(conflict.getCode()).isEqualTo(IdempotencyConflictException.CODE_TRANSACTION_CONFLICT);
                });

        verify(repository, never()).saveAndFlush(any());
        verifyNoInteractions(publisher);
    }

    @Test
    @DisplayName("در دریافت هم‌زمان پیام‌های یکسان، فقط یک ثبت موفق و یک رویداد اجرا داریم")
    void concurrentIdenticalRequestsAreDeduplicatedOnUniqueViolation() throws Exception {
        UUID txId = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        AtomicReference<SettlementTransfer> committed = new AtomicReference<>();

        when(repository.findByIdempotencyKey(opId.toString()))
                .thenAnswer(inv -> Optional.ofNullable(committed.get()));
        when(repository.findById(txId))
                .thenAnswer(inv -> Optional.ofNullable(committed.get()));
        when(repository.saveAndFlush(any(SettlementTransfer.class)))
                .thenAnswer(inv -> {
                    SettlementTransfer incoming = inv.getArgument(0);
                    if (committed.compareAndSet(null, incoming)) {
                        return incoming;
                    }
                    throw new DataIntegrityViolationException("duplicate key value violates unique constraint");
                });

        TransferIngestionService svc = service();
        int threads = 6;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<TransferIngestionResult>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return svc.acceptIdempotently(command(txId, opId, IBAN, 2_500_000L));
            }));
        }

        ready.await(5, TimeUnit.SECONDS);
        start.countDown();

        List<TransferIngestionResult> results = new ArrayList<>();
        for (Future<TransferIngestionResult> future : futures) {
            results.add(future.get(5, TimeUnit.SECONDS));
        }
        pool.shutdown();

        long createdCount = results.stream()
                .filter(r -> r.outcome() == TransferIngestionResult.Outcome.CREATED)
                .count();
        long duplicateCount = results.stream()
                .filter(TransferIngestionResult::isDuplicate)
                .count();

        assertThat(createdCount).isEqualTo(1);
        assertThat(duplicateCount).isEqualTo(threads - 1);
        verify(publisher, times(1)).publishEvent(new TransferAcceptedEvent(txId, "RTGS"));
    }
}
