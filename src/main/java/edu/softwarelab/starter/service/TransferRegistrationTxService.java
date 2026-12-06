package edu.softwarelab.starter.service;

import edu.softwarelab.starter.entity.SettlementTransfer;
import edu.softwarelab.starter.repository.SettlementTransferRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

/**
 * مرز تراکنش مستقل (REQUIRES_NEW) برای ثبت اولیه‌ی تراکنش و خواندن رکورد برنده هنگام رقابت هم‌زمان.
 * اگر insert به دلیل تکرار کلید شکست بخورد، این تراکنش rollback می‌شود و رویداد AFTER_COMMIT
 * هیچ‌گاه برای درخواست بازنده اجرا نخواهد شد.
 */
@Service
public class TransferRegistrationTxService {

    private final SettlementTransferRepository repository;
    private final ApplicationEventPublisher publisher;

    public TransferRegistrationTxService(
            SettlementTransferRepository repository,
            ApplicationEventPublisher publisher) {
        this.repository = repository;
        this.publisher = publisher;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public SettlementTransfer registerNew(SettlementTransfer transfer) {
        SettlementTransfer saved = repository.saveAndFlush(transfer);
        SettlementTransfer persisted = saved != null ? saved : transfer;
        publisher.publishEvent(new TransferAcceptedEvent(persisted.getId(), persisted.getSettlementType()));
        return persisted;
    }

    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public Optional<SettlementTransfer> findByIdempotencyKey(String idempotencyKey) {
        return repository.findByIdempotencyKey(idempotencyKey);
    }

    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public Optional<SettlementTransfer> findById(UUID transactionId) {
        return repository.findById(transactionId);
    }
}
