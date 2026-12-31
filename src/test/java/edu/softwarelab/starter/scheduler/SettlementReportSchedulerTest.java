package edu.softwarelab.starter.scheduler;

import edu.softwarelab.starter.PostgresIntegrationTest;
import edu.softwarelab.starter.producer.ReportKafkaProducer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class SettlementReportSchedulerTest extends PostgresIntegrationTest {

    @MockBean
    private ReportKafkaProducer reportProducer;

    @Autowired
    private SettlementReportScheduler scheduler;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void cleanTable() {
        jdbc.update("DELETE FROM settlement_daily_reports");
    }

    @Test
    void failedSendIsRecordedAsFailedAndRetriedSuccessfullyLater() {
        LocalDate date = LocalDate.of(2026, 10, 19);
        doThrow(new RuntimeException("Kafka down"))
                .doNothing()
                .when(reportProducer).sendDailyReport(any());

        boolean firstAttempt = scheduler.publishReportForDate(date);
        assertThat(firstAttempt).isFalse();
        assertThat(jdbc.queryForObject(
                "SELECT status FROM settlement_daily_reports WHERE business_date = ?",
                String.class, date)).isEqualTo("FAILED");

        boolean secondAttempt = scheduler.publishReportForDate(date);
        assertThat(secondAttempt).isTrue();
        assertThat(jdbc.queryForObject(
                "SELECT status FROM settlement_daily_reports WHERE business_date = ?",
                String.class, date)).isEqualTo("SENT");

        // تکرار بعدی دیگر ارسال نمی‌کند
        boolean thirdAttempt = scheduler.publishReportForDate(date);
        assertThat(thirdAttempt).isTrue();
        verify(reportProducer, times(2)).sendDailyReport(any());
    }

    @Test
    void recoverMissingOrFailedReportsPublishesYesterdayWhenMissed() {
        doNothing().when(reportProducer).sendDailyReport(any());
        LocalDate yesterday = LocalDate.now(ZoneId.of("Asia/Tehran")).minusDays(1);

        scheduler.recoverMissingOrFailedReportsNow();

        assertThat(jdbc.queryForObject(
                "SELECT status FROM settlement_daily_reports WHERE business_date = ?",
                String.class, yesterday)).isEqualTo("SENT");
        verify(reportProducer, times(1)).sendDailyReport(any());
    }
}
