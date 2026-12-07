package edu.softwarelab.starter.controller;

import edu.softwarelab.starter.health.DependencyHealth;
import edu.softwarelab.starter.health.ReadinessCheckService;
import edu.softwarelab.starter.health.ReadinessReport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.hamcrest.Matchers.notNullValue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(HealthController.class)
class HealthControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private ReadinessCheckService readinessCheckService;

    @Test
    @DisplayName("GET /health زنده‌بودن فرایند را بدون فراخوانی وابستگی‌ها گزارش می‌کند")
    void healthReturns200UpWithoutCheckingDependencies() throws Exception {
        mockMvc.perform(get("/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));

        verifyNoInteractions(readinessCheckService);
    }

    @Test
    @DisplayName("GET /ready وقتی دیتابیس و Kafka آماده باشند HTTP 200 برمی‌گرداند")
    void readyReturns200WhenAllDependenciesUp() throws Exception {
        Map<String, DependencyHealth> deps = new LinkedHashMap<>();
        deps.put("database", DependencyHealth.up("database"));
        deps.put("kafka", DependencyHealth.up("kafka"));
        when(readinessCheckService.checkReadiness(anyString()))
                .thenReturn(new ReadinessReport(true, deps));

        mockMvc.perform(get("/ready").header("X-Correlation-ID", "corr-ready-200"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.database").value("UP"))
                .andExpect(jsonPath("$.kafka").value("UP"));

        verify(readinessCheckService).checkReadiness("corr-ready-200");
    }

    @Test
    @DisplayName("GET /ready در صورت آماده‌نبودن دیتابیس HTTP 503 و RFC 9457 برمی‌گرداند")
    void readyReturns503WhenDatabaseDown() throws Exception {
        Map<String, DependencyHealth> deps = new LinkedHashMap<>();
        deps.put("database", DependencyHealth.down("database", "PostgreSQL connection refused"));
        deps.put("kafka", DependencyHealth.up("kafka"));
        when(readinessCheckService.checkReadiness("corr-db-down"))
                .thenReturn(new ReadinessReport(false, deps));

        mockMvc.perform(get("/ready").header("X-Correlation-ID", "corr-db-down"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().contentType(MediaType.parseMediaType("application/problem+json")))
                .andExpect(jsonPath("$.status").value(503))
                .andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"))
                .andExpect(jsonPath("$.dependencies.database").value("DOWN"))
                .andExpect(jsonPath("$.dependencies.kafka").value("UP"))
                .andExpect(jsonPath("$.correlation_id").value("corr-db-down"));
    }

    @Test
    @DisplayName("GET /ready در صورت آماده‌نبودن Kafka بدون نیاز به پیام آزمایشی HTTP 503 برمی‌گرداند")
    void readyReturns503WhenKafkaDownAndGeneratesCorrelationIdIfMissing() throws Exception {
        Map<String, DependencyHealth> deps = new LinkedHashMap<>();
        deps.put("database", DependencyHealth.up("database"));
        deps.put("kafka", DependencyHealth.down("kafka", "Failed to reach Kafka cluster 's3'"));
        when(readinessCheckService.checkReadiness(anyString()))
                .thenReturn(new ReadinessReport(false, deps));

        mockMvc.perform(get("/ready"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().contentType(MediaType.parseMediaType("application/problem+json")))
                .andExpect(jsonPath("$.status").value(503))
                .andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"))
                .andExpect(jsonPath("$.dependencies.database").value("UP"))
                .andExpect(jsonPath("$.dependencies.kafka").value("DOWN"))
                .andExpect(jsonPath("$.correlation_id").value(notNullValue()));
    }
}
