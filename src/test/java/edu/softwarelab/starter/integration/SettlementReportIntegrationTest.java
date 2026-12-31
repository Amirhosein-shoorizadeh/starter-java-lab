package edu.softwarelab.starter.integration;

import edu.softwarelab.starter.PostgresIntegrationTest;
import edu.softwarelab.starter.dto.CursorPageResponse;
import edu.softwarelab.starter.dto.ReportResultEvent;
import edu.softwarelab.starter.dto.SettlementDailyReportEvent;
import edu.softwarelab.starter.dto.SettlementReportItem;
import edu.softwarelab.starter.entity.SettlementStatus;
import edu.softwarelab.starter.entity.SettlementTransfer;
import edu.softwarelab.starter.repository.SettlementTransferRepository;
import edu.softwarelab.starter.service.SettlementReportService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@Transactional
class SettlementReportIntegrationTest extends PostgresIntegrationTest {

    private static final ZoneId TEHRAN_ZONE = ZoneId.of("Asia/Tehran");

    @Autowired
    private SettlementReportService reportService;

    @Autowired
    private SettlementTransferRepository repository;

    private LocalDate testDate;

    @BeforeEach
    void setUp() {
        testDate = LocalDate.of(2026, 10, 20);
        repository.deleteAll();
    }

    private SettlementTransfer persistTransfer(Long amount, String status, OffsetDateTime settledAt) {
        SettlementTransfer transfer = new SettlementTransfer();
        transfer.setId(UUID.randomUUID());
        transfer.setIdempotencyKey("key-" + UUID.randomUUID());
        transfer.setCorrelationId(UUID.randomUUID().toString());
        transfer.setSourceIban("IR111111111111111111111111");
        transfer.setDestinationIban("IR222222222222222222222222");
        transfer.setAmount(amount);
        transfer.setCurrency("IRR");
        transfer.setSettlementType("PAYA");
        transfer.setStatus(status); // استفاده از وضعیت معتبر پایگاه داده: SETTLED
        transfer.setCreatedAt(settledAt.minusMinutes(10));
        transfer.setSettledAt(settledAt);
        return repository.save(transfer);
    }

    @Test
    @DisplayName("Integration 1: واکشی تراکنش‌های نهایی‌شده با وضعیت SETTLED از دیتابیس واقعی")
    void testFetchAndAggregateFromDatabase() {
        OffsetDateTime settledTime = testDate.atTime(10, 30).atZone(TEHRAN_ZONE).toOffsetDateTime();
        persistTransfer(350_000L, SettlementStatus.SETTLED, settledTime);

        SettlementDailyReportEvent report = reportService.generateDailyReport(testDate, UUID.randomUUID(), UUID.randomUUID());

        assertThat(report.data().transactions()).hasSize(1);
        assertThat(report.data().summary().totalAmount()).isEqualTo(350_000L);
        assertThat(report.data().summary().totalCount()).isEqualTo(1);
        assertThat(report.data().summary().successCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("Integration 2: فیلتر کردن دقیق بازه زمانی تاریخ تهران و عدم ورود سایر روزها")
    void testDateFilterExcludesOtherDates() {
        OffsetDateTime todaySettled = testDate.atTime(12, 0).atZone(TEHRAN_ZONE).toOffsetDateTime();
        OffsetDateTime tomorrowSettled = testDate.plusDays(1).atTime(12, 0).atZone(TEHRAN_ZONE).toOffsetDateTime();

        persistTransfer(100_000L, SettlementStatus.SETTLED, todaySettled);
        persistTransfer(900_000L, SettlementStatus.SETTLED, tomorrowSettled);

        SettlementDailyReportEvent report = reportService.generateDailyReport(testDate, UUID.randomUUID(), UUID.randomUUID());

        assertThat(report.data().summary().totalCount()).isEqualTo(1);
        assertThat(report.data().summary().totalAmount()).isEqualTo(100_000L);
    }

    @Test
    @DisplayName("Integration 3: واکشی صفحه‌بندی Cursor-based از دیتابیس واقعی به ترتیب settled_at ASC")
    void testCursorPaginationFromDatabase() {
        OffsetDateTime t1 = testDate.atTime(10, 0).atZone(TEHRAN_ZONE).toOffsetDateTime();
        OffsetDateTime t2 = testDate.atTime(11, 0).atZone(TEHRAN_ZONE).toOffsetDateTime();
        OffsetDateTime t3 = testDate.atTime(12, 0).atZone(TEHRAN_ZONE).toOffsetDateTime();

        SettlementTransfer oldest = persistTransfer(100_000L, SettlementStatus.SETTLED, t1);
        SettlementTransfer middle = persistTransfer(200_000L, SettlementStatus.SETTLED, t2);
        SettlementTransfer newest = persistTransfer(300_000L, SettlementStatus.FAILED, t3);

        CursorPageResponse<SettlementReportItem> page1 = reportService.getDailyReportTransactionsPage(testDate, 2, null);
        assertThat(page1.items()).extracting(SettlementReportItem::transactionId)
                .containsExactly(oldest.getId(), middle.getId());
        assertThat(page1.nextCursor()).isNotNull();

        CursorPageResponse<SettlementReportItem> page2 = reportService.getDailyReportTransactionsPage(testDate, 2, page1.nextCursor());
        assertThat(page2.items()).extracting(SettlementReportItem::transactionId)
                .containsExactly(newest.getId());
        assertThat(page2.nextCursor()).isNull();
    }

    @Test
    @DisplayName("Integration 4: تأیید گزارش S6 وضعیت SETTLED را به SETTLED_CONFIRMED تغییر می‌دهد")
    void testAcceptedReportResultConfirmsSettledTransfers() {
        OffsetDateTime settledTime = testDate.atTime(14, 0).atZone(TEHRAN_ZONE).toOffsetDateTime();
        SettlementTransfer settled = persistTransfer(250_000L, SettlementStatus.SETTLED, settledTime);
        SettlementTransfer failed = persistTransfer(100_000L, SettlementStatus.FAILED, settledTime);

        ReportResultEvent accepted = new ReportResultEvent(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                "S6-RECON",
                "ReportResultEvent.v1",
                new ReportResultEvent.ReportResultData(
                        UUID.randomUUID(),
                        testDate,
                        "ACCEPTED",
                        OffsetDateTime.now(),
                        2L,
                        null
                )
        );

        reportService.processReportResult(accepted);

        assertThat(repository.findById(settled.getId()).orElseThrow().getStatus())
                .isEqualTo(SettlementStatus.SETTLED_CONFIRMED);
        assertThat(repository.findById(failed.getId()).orElseThrow().getStatus())
                .isEqualTo(SettlementStatus.FAILED);
    }
}
