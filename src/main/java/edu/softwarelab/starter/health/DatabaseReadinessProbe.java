package edu.softwarelab.starter.health;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;

/**
 * بررسی آمادگی اتصال به پایگاه‌داده‌ی PostgreSQL بدون تغییر وضعیت تراکنش‌ها.
 */
@Component
public class DatabaseReadinessProbe implements DependencyProbe {

    private static final Logger log = LoggerFactory.getLogger(DatabaseReadinessProbe.class);
    public static final String DEPENDENCY_NAME = "database";

    private final DataSource dataSource;
    private final int timeoutSeconds;

    public DatabaseReadinessProbe(
            DataSource dataSource,
            @Value("${readiness.database.timeout-seconds:2}") int timeoutSeconds) {
        this.dataSource = dataSource;
        this.timeoutSeconds = timeoutSeconds;
    }

    @Override
    public DependencyHealth check() {
        try (Connection connection = dataSource.getConnection()) {
            if (connection.isValid(timeoutSeconds)) {
                log.debug("Database readiness check succeeded");
                return DependencyHealth.up(DEPENDENCY_NAME);
            }
            log.warn("Database readiness check failed: connection.isValid({}) returned false", timeoutSeconds);
            return DependencyHealth.down(
                    DEPENDENCY_NAME,
                    "Database validation query timed out or connection is invalid.");
        } catch (Exception ex) {
            log.warn("Database readiness check failed: {}", ex.getMessage());
            return DependencyHealth.down(
                    DEPENDENCY_NAME,
                    "Failed to connect to PostgreSQL database: " + ex.getMessage());
        }
    }
}
