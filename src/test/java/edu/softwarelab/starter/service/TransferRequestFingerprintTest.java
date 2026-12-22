package edu.softwarelab.starter.service;

import edu.softwarelab.starter.entity.SettlementTransfer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class TransferRequestFingerprintTest {

    private static final UUID TX_ID = UUID.fromString("2c4b5314-a624-4a95-a103-b12362e74073");
    private static final String IBAN = "IR430120000000000000000001";

    @Test
    @DisplayName("اثر انگشت برای ورودی یکسان قطعی و ۶۴ کاراکتری است")
    void computeHashIsDeterministicSha256Hex() {
        String h1 = TransferRequestFingerprint.computeHash(TX_ID, IBAN, 2_500_000L, "IRR", "RTGS");
        String h2 = TransferRequestFingerprint.computeHash(TX_ID, IBAN, 2_500_000L, "IRR", "RTGS");

        assertThat(h1).hasSize(64).matches("^[0-9a-f]{64}$");
        assertThat(h1).isEqualTo(h2);
    }

    @Test
    @DisplayName("تغییر هر فیلد تجاری اثر انگشت را تغییر می‌دهد")
    void computeHashChangesWhenBusinessFieldChanges() {
        String base = TransferRequestFingerprint.computeHash(TX_ID, IBAN, 2_500_000L, "IRR", "RTGS");

        assertThat(TransferRequestFingerprint.computeHash(UUID.randomUUID(), IBAN, 2_500_000L, "IRR", "RTGS"))
                .isNotEqualTo(base);
        assertThat(TransferRequestFingerprint.computeHash(TX_ID, "IR000120000000000000000002", 2_500_000L, "IRR", "RTGS"))
                .isNotEqualTo(base);
        assertThat(TransferRequestFingerprint.computeHash(TX_ID, IBAN, 2_500_001L, "IRR", "RTGS"))
                .isNotEqualTo(base);
        assertThat(TransferRequestFingerprint.computeHash(TX_ID, IBAN, 2_500_000L, "USD", "RTGS"))
                .isNotEqualTo(base);
        assertThat(TransferRequestFingerprint.computeHash(TX_ID, IBAN, 2_500_000L, "IRR", "PAYA"))
                .isNotEqualTo(base);
    }

    @Test
    @DisplayName("تطبیق کامل با رکورد ذخیره‌شده و رد مغایرت فیلد یا هش")
    void matchesChecksFieldsAndStoredHash() {
        String hash = TransferRequestFingerprint.computeHash(TX_ID, IBAN, 2_500_000L, "IRR", "RTGS");

        SettlementTransfer existing = new SettlementTransfer();
        existing.setId(TX_ID);
        existing.setDestinationIban(IBAN);
        existing.setAmount(2_500_000L);
        existing.setCurrency("IRR");
        existing.setSettlementType("RTGS");
        existing.setRequestHash(hash);

        assertThat(TransferRequestFingerprint.matches(existing, TX_ID, IBAN, 2_500_000L, "IRR", "RTGS", hash))
                .isTrue();
        assertThat(TransferRequestFingerprint.matches(existing, TX_ID, IBAN, 3_000_000L, "IRR", "RTGS", hash))
                .isFalse();
        assertThat(TransferRequestFingerprint.matches(existing, TX_ID, IBAN, 2_500_000L, "IRR", "RTGS", "deadbeef"))
                .isFalse();
        assertThat(TransferRequestFingerprint.matches(null, TX_ID, IBAN, 2_500_000L, "IRR", "RTGS", hash))
                .isFalse();
    }

    @Test
    @DisplayName("برای رکوردهای قدیمی بدون request_hash تطبیق میدانی انجام می‌شود")
    void matchesFallsBackToFieldComparisonWhenLegacyHashIsNull() {
        SettlementTransfer legacy = new SettlementTransfer();
        legacy.setId(TX_ID);
        legacy.setDestinationIban(IBAN);
        legacy.setAmount(2_500_000L);
        legacy.setCurrency("IRR");
        legacy.setSettlementType("RTGS");
        legacy.setRequestHash(null);

        String hash = TransferRequestFingerprint.computeHash(TX_ID, IBAN, 2_500_000L, "IRR", "RTGS");
        assertThat(TransferRequestFingerprint.matches(legacy, TX_ID, IBAN, 2_500_000L, "IRR", "RTGS", hash))
                .isTrue();
    }
}
