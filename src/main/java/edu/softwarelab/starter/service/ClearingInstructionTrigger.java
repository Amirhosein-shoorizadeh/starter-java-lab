package edu.softwarelab.starter.service;

import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * اجرای ناهمگام پردازش دستور تسویه فقط پس از commit موفق در پایگاه‌داده.
 */
@Component
public class ClearingInstructionTrigger {

    private final ClearingSettlementProcessor processor;

    public ClearingInstructionTrigger(ClearingSettlementProcessor processor) {
        this.processor = processor;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onAccepted(ClearingInstructionAcceptedEvent event) {
        if (event != null && event.transferId() != null) {
            processor.processAsync(event.transferId());
        }
    }
}
