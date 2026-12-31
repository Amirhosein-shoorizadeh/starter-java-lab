package edu.softwarelab.starter.service;

import edu.softwarelab.starter.dto.CursorPageResponse;
import edu.softwarelab.starter.dto.ReportResultEvent;
import edu.softwarelab.starter.dto.SettlementDailyReportEvent;
import edu.softwarelab.starter.dto.SettlementReportItem;
import edu.softwarelab.starter.dto.SettlementReportSummary;
import edu.softwarelab.starter.entity.SettlementStatus;
import edu.softwarelab.starter.entity.SettlementTransfer;
import edu.softwarelab.starter.exception.ValidationException;
import edu.softwarelab.starter.repository.SettlementTransferRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Service
public class SettlementReportService {

    private static final ZoneId TEHRAN_ZONE = ZoneId.of("Asia/Tehran");
    private static final Set<String> FINALIZED_STATUSES = Set.of("SETTLED", "SETTLED_CONFIRMED", "FAILED", "SUCCESS");
    private static final Logger log = LoggerFactory.getLogger(SettlementReportService.class);

    private final SettlementTransferRepository transferRepository;
    private final JdbcTemplate jdbcTemplate;

    public SettlementReportService(SettlementTransferRepository transferRepository) {
        this(transferRepository, null);
    }

    @Autowired
    public SettlementReportService(SettlementTransferRepository transferRepository, JdbcTemplate jdbcTemplate) {
        this.transferRepository = transferRepository;
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * متد مخصوص اجرای خودکار (کرون‌جاب نیمه‌شب)
     */
    @Transactional(readOnly = true)
    public SettlementDailyReportEvent generateDailyReport(LocalDate businessDate) {
        return generateDailyReport(businessDate, UUID.randomUUID(), null);
    }

    /**
     * متد اصلی تولید گزارش (قابل استفاده هم برای کرون‌جاب و هم برای پاسخ به استعلام S6)
     *
     * @param businessDate  تاریخ روز کاری مورد نظر
     * @param correlationId شناسه ردیابی لاگ‌ها (در صورت null بودن، یک مقدار جدید ساخته می‌شود)
     * @param causationId   شناسه پیام استعلام درخواست‌کننده (در حالت کرون null است)
     * @return ساختار نهایی گزارش آماده ارسال
     */
    @Transactional(readOnly = true)
    public SettlementDailyReportEvent generateDailyReport(LocalDate businessDate, UUID correlationId, UUID causationId) {
        log.info("Generating daily report: business_date={}, correlation_id={}, causation_id={}",
                businessDate, correlationId, causationId);

        OffsetDateTime fromDate = businessDate.atStartOfDay(TEHRAN_ZONE).toOffsetDateTime();
        OffsetDateTime toDate = businessDate.plusDays(1).atStartOfDay(TEHRAN_ZONE).toOffsetDateTime();

        List<SettlementTransfer> transfers = transferRepository.findFinalizedTransfersForReport(
                fromDate,
                toDate,
                FINALIZED_STATUSES
        );

        List<SettlementReportItem> items = transfers.stream()
                .map(this::mapToReportItem)
                .toList();

        SettlementReportSummary summary = calculateSummary(items);
        UUID reportId = generateDeterministicReportId(businessDate);

        log.info("Daily report generated: report_id={}, total_records={}, total_amount={}",
                reportId, summary.totalCount(), summary.totalAmount());

        SettlementDailyReportEvent.ReportData reportData = new SettlementDailyReportEvent.ReportData(
                reportId,
                businessDate,
                OffsetDateTime.now(),
                summary,
                items
        );

        return new SettlementDailyReportEvent(
                UUID.randomUUID(),
                correlationId != null ? correlationId : UUID.randomUUID(),
                causationId,
                "S5-STL",
                "SettlementDailyReport.v1",
                reportData
        );
    }

    @Transactional(readOnly = true)
    public CursorPageResponse<SettlementReportItem> getDailyReportTransactionsPage(
            LocalDate businessDate,
            int limit,
            String cursor
    ) {
        int pageSize = Math.max(1, Math.min(limit, 200));
        OffsetDateTime fromDate = businessDate.atStartOfDay(TEHRAN_ZONE).toOffsetDateTime();
        OffsetDateTime toDate = businessDate.plusDays(1).atStartOfDay(TEHRAN_ZONE).toOffsetDateTime();
        PageRequest pageable = PageRequest.of(0, pageSize + 1);

        List<SettlementTransfer> rows;
        if (cursor == null || cursor.isBlank()) {
            rows = transferRepository.findFinalizedTransfersPage(
                    fromDate, toDate, FINALIZED_STATUSES, pageable);
        } else {
            OffsetDateTime cursorSettledAt;
            UUID cursorId;
            try {
                String decoded = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
                String[] parts = decoded.split("\\|", 2);
                if (parts.length != 2) {
                    throw new ValidationException("cursor", "Invalid pagination cursor");
                }
                cursorSettledAt = OffsetDateTime.parse(parts[0]);
                cursorId = UUID.fromString(parts[1]);
            } catch (IllegalArgumentException | DateTimeParseException ex) {
                throw new ValidationException("cursor", "Invalid pagination cursor");
            }
            rows = transferRepository.findFinalizedTransfersAfterCursor(
                    fromDate, toDate, FINALIZED_STATUSES, cursorSettledAt, cursorId, pageable);
        }

        boolean hasMore = rows.size() > pageSize;
        List<SettlementTransfer> pageRows = hasMore ? rows.subList(0, pageSize) : rows;
        List<SettlementReportItem> items = pageRows.stream()
                .map(this::mapToReportItem)
                .toList();

        String nextCursor = null;
        if (hasMore && !pageRows.isEmpty()) {
            SettlementTransfer last = pageRows.get(pageRows.size() - 1);
            if (last.getSettledAt() != null) {
                String raw = last.getSettledAt().toString() + "|" + last.getId().toString();
                nextCursor = Base64.getUrlEncoder().withoutPadding()
                        .encodeToString(raw.getBytes(StandardCharsets.UTF_8));
            }
        }

        return new CursorPageResponse<>(items, nextCursor);
    }


    @Transactional
    public void processReportResult(ReportResultEvent event) {
        if (event == null || event.data() == null) {
            log.warn("Skipping null or empty ReportResultEvent.");
            return;
        }

        var data = event.data();
        UUID reportId = data.reportId();
        LocalDate businessDate = data.businessDate();
        String outcome = data.outcome();

        log.info("Processing report result: report_id={}, business_date={}, outcome={}",
                reportId, businessDate, outcome);

        if ("ACCEPTED".equalsIgnoreCase(outcome)) {
            OffsetDateTime fromDate = businessDate.atStartOfDay(TEHRAN_ZONE).toOffsetDateTime();
            OffsetDateTime toDate = businessDate.plusDays(1).atStartOfDay(TEHRAN_ZONE).toOffsetDateTime();

            int updatedCount = transferRepository.updateTransfersStatusForBusinessDate(
                    fromDate,
                    toDate,
                    List.of(SettlementStatus.SETTLED, "SUCCESS"),
                    SettlementStatus.SETTLED_CONFIRMED
            );
            if (jdbcTemplate != null) {
                jdbcTemplate.update("""
                        UPDATE settlement_daily_reports
                           SET status = 'CONFIRMED',
                               confirmed_at = COALESCE(confirmed_at, now())
                         WHERE business_date = ?
                        """, businessDate);
            }

            log.info("Successfully updated {} transfers to SETTLED_CONFIRMED for business_date={}",
                    updatedCount, businessDate);

        } else if ("REJECTED".equalsIgnoreCase(outcome)) {
            String code = data.error() != null ? data.error().code() : "UNKNOWN";
            String detail = data.error() != null ? data.error().detail() : "No details provided";

            log.error("Report REJECTED by S6! report_id={}, business_date={}, error_code={}, detail={}",
                    reportId, businessDate, code, detail);
        } else {
            log.warn("Received unrecognized report outcome: {}", outcome);
        }
    }

    private SettlementReportItem mapToReportItem(SettlementTransfer transfer) {
        return new SettlementReportItem(
                transfer.getId(),
                transfer.getCorrelationId(),
                transfer.getIdempotencyKey(),
                transfer.getSourceIban(),
                transfer.getDestinationIban(),
                transfer.getAmount(),
                transfer.getCurrency(),
                transfer.getSettlementType(),
                transfer.getStatus(),
                transfer.getFailureReason(),
                transfer.getCreatedAt(),
                transfer.getSettledAt()
        );
    }

    private SettlementReportSummary calculateSummary(List<SettlementReportItem> items) {
        if (items.isEmpty()) {
            return new SettlementReportSummary(0, 0, 0, 0);
        }

        long totalCount = items.size();
        long totalAmount = 0L;
        long successCount = 0L;
        long failedCount = 0L;

        for (SettlementReportItem item : items) {
    if ("SUCCESS".equalsIgnoreCase(item.status()) || "SETTLED".equalsIgnoreCase(item.status()) || "SETTLED_CONFIRMED".equalsIgnoreCase(item.status())) {
        successCount++;
        totalAmount += (item.amount() != null ? item.amount() : 0L);
    } else if ("FAILED".equalsIgnoreCase(item.status())) {
        failedCount++;
    }
}

        return new SettlementReportSummary(totalCount, totalAmount, successCount, failedCount);
    }

    private UUID generateDeterministicReportId(LocalDate businessDate) {
        String seed = "SETTLEMENT-DAILY-REPORT:" + businessDate.toString();
        return UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8));
    }
}