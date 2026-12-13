package edu.softwarelab.starter.service;

import edu.softwarelab.starter.entity.SettlementType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * صف در-حافظه برای تراکنش‌های RTGS ثبت‌شده با وضعیت PENDING تا بلافاصله پس از commit
 * برای پردازش آنی در دسترس موتور ساتنا قرار بگیرند (بدون اجرای مستقیم موتور در مرحله‌ی پذیرش).
 */
@Component
public class RtgsDispatchQueue {

    private static final Logger log = LoggerFactory.getLogger(RtgsDispatchQueue.class);

    private final Queue<UUID> readyTransferIds = new ConcurrentLinkedQueue<>();

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onRtgsTransferPending(RtgsTransferPendingEvent event) {
        if (event == null || event.transferId() == null || !SettlementType.isImmediateRtgs(event.settlementType())) {
            return;
        }
        readyTransferIds.offer(event.transferId());
        log.info("Queued PENDING {} transfer for immediate Satna engine pickup: transfer_id={}, correlation_id={}",
                event.settlementType(), event.transferId(), event.correlationId());
    }

    public UUID pollNext() {
        return readyTransferIds.poll();
    }

    public List<UUID> snapshot() {
        return List.copyOf(readyTransferIds);
    }

    public boolean contains(UUID transferId) {
        return transferId != null && readyTransferIds.contains(transferId);
    }

    public int size() {
        return readyTransferIds.size();
    }

    public void clear() {
        readyTransferIds.clear();
    }
}
