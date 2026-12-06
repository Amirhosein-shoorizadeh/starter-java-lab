package edu.softwarelab.starter.service;

import java.util.UUID;

/**
 * رویداد داخلی پس از commit موفق تراکنش RTGS در وضعیت PENDING برای قرارگیری در صف پردازش آنی ساتنا.
 */
public record RtgsTransferPendingEvent(UUID transferId, String settlementType, String correlationId) {
}
