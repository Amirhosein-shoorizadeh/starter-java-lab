package edu.softwarelab.starter.engine;

import edu.softwarelab.starter.entity.SettlementTransfer;
import edu.softwarelab.starter.entity.SettlementType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.regex.Pattern;

/** موتور پردازش دسته‌ای پایا (PAYA / ACH). */
@Component
public class PayaSettlementEngine implements SettlementEngine {

    private static final Pattern IR_IBAN = Pattern.compile("^IR\\d{24}$");

    private final long latencyMs;
    private final long maxAmount;

    public PayaSettlementEngine(
            @Value("${settlement.paya.latency-ms:0}") long latencyMs,
            @Value("${settlement.paya.max-amount:100000000000}") long maxAmount) {
        this.latencyMs = latencyMs;
        this.maxAmount = maxAmount;
    }

    @Override
    public boolean supports(String settlementType) {
        return SettlementType.isBatchPaya(settlementType);
    }

    @Override
    public SettlementDecision decide(SettlementTransfer t) {
        if (!supports(t.getSettlementType())) {
            throw new IllegalArgumentException("PayaSettlementEngine cannot process type " + t.getSettlementType());
        }
        if (t.getAmount() == null || t.getAmount() <= 0) {
            return SettlementDecision.failed("INVALID_AMOUNT", "Amount must be a positive integer");
        }
        if (t.getAmount() > maxAmount) {
            return SettlementDecision.failed("AMOUNT_LIMIT_EXCEEDED", "Amount exceeds the PAYA limit");
        }
        if (!"IRR".equals(t.getCurrency())) {
            return SettlementDecision.failed("INVALID_CURRENCY", "Only IRR is supported");
        }
        if (t.getDestinationIban() == null || !IR_IBAN.matcher(t.getDestinationIban()).matches()) {
            return SettlementDecision.failed("INVALID_DESTINATION_IBAN", "Destination IBAN must be IR followed by 24 digits");
        }
        simulateLatency();
        return SettlementDecision.settled();
    }

    private void simulateLatency() {
        if (latencyMs <= 0) {
            return;
        }
        try {
            Thread.sleep(latencyMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TransientSettlementException("Interrupted while waiting for PAYA batch cycle");
        }
    }
}
