package edu.softwarelab.starter;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * پایه‌ی تست‌های یکپارچه: یک Postgres واقعی در Docker (یک بار برای همه‌ی کلاس‌ها).
 * به Docker روشن نیاز دارد. listenerهای Kafka در تست غیرفعال‌اند.
 */
@SpringBootTest
@TestPropertySource(properties = {
        "kafka.listeners.auto-startup=false",
        "spring.task.scheduling.enabled=false",
        "settlement.rtgs.latency-ms=0",
        "settlement.simulator.delay-ms=0",
        "settlement.webhook.relay-enabled=false",
        "settlement.recovery.enabled=false"
})
public abstract class PostgresIntegrationTest {

    private static final boolean USE_CI_DATABASE = "true".equalsIgnoreCase(System.getenv("CI"));
    protected static final PostgreSQLContainer<?> POSTGRES = USE_CI_DATABASE
            ? null
            : new PostgreSQLContainer<>("postgres:16");

    static {
        if (POSTGRES != null) {
            POSTGRES.start();
        }
    }

    @DynamicPropertySource
    static void datasourceProperties(DynamicPropertyRegistry registry) {
        if (POSTGRES == null) {
            registry.add("spring.datasource.url", () -> System.getenv("DB_URL"));
            registry.add("spring.datasource.username", () -> System.getenv("DB_USERNAME"));
            registry.add("spring.datasource.password", () -> System.getenv("DB_PASSWORD"));
        } else {
            registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
            registry.add("spring.datasource.username", POSTGRES::getUsername);
            registry.add("spring.datasource.password", POSTGRES::getPassword);
        }
    }
}
