package edu.softwarelab.starter.scheduler;

import edu.softwarelab.starter.dto.SettlementDailyReportEvent;
import edu.softwarelab.starter.producer.ReportKafkaProducer;
import edu.softwarelab.starter.service.SettlementReportService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;

@Component
public class SettlementReportScheduler {

    private static final Logger log = LoggerFactory.getLogger(SettlementReportScheduler.class);
    private static final ZoneId TEHRAN_ZONE = ZoneId.of("Asia/Tehran");

    private final SettlementReportService reportService;
    private final ReportKafkaProducer kafkaProducer;
    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;
    private final boolean schedulerEnabled;

    public SettlementReportScheduler(SettlementReportService reportService,
                                     ReportKafkaProducer kafkaProducer,
                                     JdbcTemplate jdbcTemplate,
                                     Clock clock,
                                     @Value("${settlement.report.scheduler-enabled:true}") boolean schedulerEnabled) {
        this.reportService = reportService;
        this.kafkaProducer = kafkaProducer;
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
        this.schedulerEnabled = schedulerEnabled;
    }

    @Scheduled(cron = "${settlement.report.cron:0 0 0 * * *}", zone = "Asia/Tehran")
    public void runEndOfDayReport() {
        if (!schedulerEnabled) {
            return;
        }
        LocalDate yesterday = LocalDate.now(clock.withZone(TEHRAN_ZONE)).minusDays(1);
        publishReportForDate(yesterday);
    }

    /**
     * جبران گزارش‌های ارسال‌نشده یا ناموفق (مثلاً اگر سرویس نیمه‌شب خاموش بوده یا Kafka قطع بوده است).
     */
    @Scheduled(fixedDelayString = "${settlement.report.retry-ms:60000}")
    public void recoverMissingOrFailedReports() {
        if (!schedulerEnabled) {
            return;
        }
        recoverMissingOrFailedReportsNow();
    }

    public void recoverMissingOrFailedReportsNow() {
        LocalDate yesterday = LocalDate.now(clock.withZone(TEHRAN_ZONE)).minusDays(1);
        publishReportForDate(yesterday);

        List<LocalDate> pendingOrFailed = jdbcTemplate.queryForList("""
                SELECT business_date
                  FROM settlement_daily_reports
                 WHERE status IN ('PENDING', 'FAILED')
                   AND business_date >= ?
                   AND business_date < ?
                 ORDER BY business_date ASC
                """, LocalDate.class, yesterday.minusDays(7), yesterday);
        for (LocalDate date : pendingOrFailed) {
            publishReportForDate(date);
        }
    }

    public boolean publishReportForDate(LocalDate targetDate) {
        SettlementDailyReportEvent report = reportService.generateDailyReport(targetDate);
        OffsetDateTime now = OffsetDateTime.now(clock);

        jdbcTemplate.update("""
                INSERT INTO settlement_daily_reports
                    (business_date, report_id, status, attempt_count, last_attempt_at)
                VALUES (?, ?, 'PENDING', 0, ?)
                ON CONFLICT (business_date) DO NOTHING
                """, targetDate, report.data().reportId(), now);

        String currentStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM settlement_daily_reports WHERE business_date = ?",
                String.class, targetDate);

        if ("SENT".equals(currentStatus) || "CONFIRMED".equals(currentStatus)) {
            log.debug("Daily report for business_date={} already {}; skipping", targetDate, currentStatus);
            return true;
        }

        jdbcTemplate.update("""
                UPDATE settlement_daily_reports
                   SET attempt_count = attempt_count + 1,
                       last_attempt_at = ?
                 WHERE business_date = ?
                """, now, targetDate);

        try {
            kafkaProducer.sendDailyReport(report);
            jdbcTemplate.update("""
                    UPDATE settlement_daily_reports
                       SET status = 'SENT',
                           sent_at = ?,
                           last_error = NULL
                     WHERE business_date = ?
                    """, OffsetDateTime.now(clock), targetDate);
            log.info("End-of-Day Report Job completed successfully for business_date={}, report_id={}",
                    targetDate, report.data().reportId());
            return true;
        } catch (Exception e) {
            String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            if (message.length() > 500) {
                message = message.substring(0, 500);
            }
            jdbcTemplate.update("""
                    UPDATE settlement_daily_reports
                       SET status = 'FAILED',
                           last_error = ?
                     WHERE business_date = ?
                    """, message, targetDate);
            log.error("End-of-Day Report Job failed for business_date={}. Error: {}", targetDate, message, e);
            return false;
        }
    }
}
