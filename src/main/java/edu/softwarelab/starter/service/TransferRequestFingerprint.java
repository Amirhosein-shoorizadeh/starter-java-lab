package edu.softwarelab.starter.service;

import edu.softwarelab.starter.entity.SettlementTransfer;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;

/**
 * تولید اثر انگشت یکتا (SHA-256) از فیلدهای تجاری و غیرتغییری درخواست انتقال
 * و تطبیق آن با رکورد ذخیره‌شده. فیلدهای انتقالی پیام مثل message_id و occurred_at
 * در محاسبه لحاظ نمی‌شوند تا ارسال مجدد معتبر با پیام تکراری متمایز نشود.
 */
public final class TransferRequestFingerprint {

    private TransferRequestFingerprint() {
    }

    public static String computeHash(
            UUID transactionId,
            String destinationIban,
            Long amount,
            String currency,
            String settlementType) {
        String canonical = String.join("|",
                transactionId != null ? transactionId.toString() : "",
                destinationIban != null ? destinationIban : "",
                amount != null ? amount.toString() : "",
                currency != null ? currency : "",
                settlementType != null ? settlementType : "");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 MessageDigest not available", e);
        }
    }

    public static boolean matches(
            SettlementTransfer existing,
            UUID transactionId,
            String destinationIban,
            Long amount,
            String currency,
            String settlementType,
            String requestHash) {
        if (existing == null) {
            return false;
        }
        boolean fieldsMatch = Objects.equals(existing.getId(), transactionId)
                && Objects.equals(existing.getDestinationIban(), destinationIban)
                && Objects.equals(existing.getAmount(), amount)
                && Objects.equals(existing.getCurrency(), currency)
                && Objects.equals(existing.getSettlementType(), settlementType);
        if (!fieldsMatch) {
            return false;
        }
        if (existing.getRequestHash() != null && requestHash != null) {
            return Objects.equals(existing.getRequestHash(), requestHash);
        }
        return true;
    }
}
