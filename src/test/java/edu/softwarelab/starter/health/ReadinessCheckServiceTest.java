package edu.softwarelab.starter.health;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ReadinessCheckServiceTest {

    @Test
    @DisplayName("وقتی تمام وابستگی‌ها آماده باشند، وضعیت کلی UP است و نتیجه لاگ می‌شود")
    void checkReadinessPassesAndLogsInfoWhenAllDependenciesUp() {
        Logger logger = (Logger) LoggerFactory.getLogger(ReadinessCheckService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            ReadinessCheckService service = new ReadinessCheckService(List.of(
                    () -> DependencyHealth.up("database"),
                    () -> DependencyHealth.up("kafka")
            ));

            ReadinessReport report = service.checkReadiness("corr-ok-1");

            assertThat(report.ready()).isTrue();
            assertThat(report.statusMap()).containsEntry("database", "UP").containsEntry("kafka", "UP");
            assertThat(appender.list).anySatisfy(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.INFO);
                assertThat(event.getFormattedMessage()).contains("corr-ok-1").contains("PASSED");
            });
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    @DisplayName("در نبود هر وابستگی ضروری، وضعیت غیرآماده است و هشدار قابل پیگیری در لاگ ثبت می‌شود")
    void checkReadinessFailsAndLogsWarnWhenDependencyDown() {
        Logger logger = (Logger) LoggerFactory.getLogger(ReadinessCheckService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            ReadinessCheckService service = new ReadinessCheckService(List.of(
                    () -> DependencyHealth.up("database"),
                    () -> DependencyHealth.down("kafka", "Broker unreachable")
            ));

            ReadinessReport report = service.checkReadiness("corr-fail-2");

            assertThat(report.ready()).isFalse();
            assertThat(report.failureSummary()).contains("kafka: Broker unreachable");
            assertThat(appender.list).anySatisfy(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.WARN);
                assertThat(event.getFormattedMessage())
                        .contains("corr-fail-2")
                        .contains("FAILED")
                        .contains("Broker unreachable");
            });
        } finally {
            logger.detachAppender(appender);
        }
    }
}
