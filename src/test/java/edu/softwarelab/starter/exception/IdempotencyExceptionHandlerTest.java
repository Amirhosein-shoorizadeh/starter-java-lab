package edu.softwarelab.starter.exception;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class IdempotencyExceptionHandlerTest {

    @RestController
    static class StubController {
        @GetMapping("/test/key-reused")
        void throwKeyReused() {
            throw IdempotencyConflictException.keyReused(
                    "op-1",
                    UUID.fromString("2c4b5314-a624-4a95-a103-b12362e74073"),
                    "corr-from-ex",
                    "Idempotency key reused with different payload"
            );
        }

        @GetMapping("/test/tx-conflict")
        void throwTxConflict() {
            throw IdempotencyConflictException.transactionConflict(
                    "op-2",
                    UUID.fromString("2c4b5314-a624-4a95-a103-b12362e74073"),
                    null,
                    "Transaction ID already registered with another key"
            );
        }
    }

    private final MockMvc mockMvc = MockMvcBuilders
            .standaloneSetup(new StubController())
            .setControllerAdvice(new IdempotencyExceptionHandler())
            .build();

    @Test
    @DisplayName("خطای استفاده مجدد از کلید با محتوای متفاوت پاسخ 409 و RFC 9457 برمی‌گرداند")
    void keyReusedReturns409ProblemJson() throws Exception {
        mockMvc.perform(get("/test/key-reused"))
                .andExpect(status().isConflict())
                .andExpect(content().contentType(MediaType.parseMediaType("application/problem+json")))
                .andExpect(jsonPath("$.type").value("https://errors.labbank.example/idempotency-conflict"))
                .andExpect(jsonPath("$.title").value("Idempotency Conflict"))
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"))
                .andExpect(jsonPath("$.detail").value("Idempotency key reused with different payload"))
                .andExpect(jsonPath("$.correlation_id").value("corr-from-ex"));
    }

    @Test
    @DisplayName("در نبود correlation_id روی استثنا از هدر X-Correlation-ID استفاده می‌شود")
    void transactionConflictFallsBackToHeaderCorrelationId() throws Exception {
        mockMvc.perform(get("/test/tx-conflict").header("X-Correlation-ID", "corr-header-99"))
                .andExpect(status().isConflict())
                .andExpect(content().contentType(MediaType.parseMediaType("application/problem+json")))
                .andExpect(jsonPath("$.code").value("TRANSACTION_ID_CONFLICT"))
                .andExpect(jsonPath("$.correlation_id").value("corr-header-99"));
    }
}
