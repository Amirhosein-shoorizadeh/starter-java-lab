package edu.softwarelab.starter.engine;

import edu.softwarelab.starter.entity.SettlementTransfer;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PayaSettlementEngineTest {

    private static final String VALID_IBAN = "IR000120000000000000000002";
    private final PayaSettlementEngine engine = new PayaSettlementEngine(0L, 1_000_000_000L);

    private static SettlementTransfer transfer(String type) {
        SettlementTransfer t = new SettlementTransfer();
        t.setSettlementType(type);
        t.setDestinationIban(VALID_IBAN);
        t.setAmount(2_500_000L);
        t.setCurrency("IRR");
        return t;
    }

    @Test
    void supportsPayaAndAchOnly() {
        assertThat(engine.supports("PAYA")).isTrue();
        assertThat(engine.supports("ACH")).isTrue();
        assertThat(engine.supports("RTGS")).isFalse();
        assertThat(engine.supports("SATNA")).isFalse();
    }

    @Test
    void settlesValidPayaAndAchTransfers() {
        assertThat(engine.decide(transfer("PAYA")).outcome()).isEqualTo(SettlementDecision.Outcome.SETTLED);
        assertThat(engine.decide(transfer("ACH")).outcome()).isEqualTo(SettlementDecision.Outcome.SETTLED);
    }

    @Test
    void rejectsUnsupportedTypeAndInvalidFields() {
        assertThatThrownBy(() -> engine.decide(transfer("RTGS"))).isInstanceOf(IllegalArgumentException.class);

        SettlementTransfer badAmount = transfer("PAYA");
        badAmount.setAmount(0L);
        assertThat(engine.decide(badAmount).failureCode()).isEqualTo("INVALID_AMOUNT");

        SettlementTransfer overLimit = transfer("ACH");
        overLimit.setAmount(1_000_000_001L);
        assertThat(engine.decide(overLimit).failureCode()).isEqualTo("AMOUNT_LIMIT_EXCEEDED");

        SettlementTransfer badIban = transfer("PAYA");
        badIban.setDestinationIban("IR123");
        assertThat(engine.decide(badIban).failureCode()).isEqualTo("INVALID_DESTINATION_IBAN");
    }
}
