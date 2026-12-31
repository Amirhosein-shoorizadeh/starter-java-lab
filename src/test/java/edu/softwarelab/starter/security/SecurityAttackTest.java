package edu.softwarelab.starter.security;

import edu.softwarelab.starter.PostgresIntegrationTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** آزمون‌های حمله‌ی جلسه ۱۲: هر آزمون هم کد پاسخ و هم بی‌اثر بودن را بررسی می‌کند. */
@AutoConfigureMockMvc
class SecurityAttackTest extends PostgresIntegrationTest {

    // کلیدهای آزمایشی همین‌جا ساخته می‌شوند
    private static final String S3_KEY = UUID.randomUUID().toString();
    private static final String OPERATOR_KEY = UUID.randomUUID().toString();
    private static final String S6_KEY = UUID.randomUUID().toString();
    private static final String IBAN = "IR430120000000000000000001";

    @DynamicPropertySource
    static void keys(DynamicPropertyRegistry registry) {
        registry.add("security.keys.s3-clearing", () -> S3_KEY);
        registry.add("security.keys.operator-report", () -> OPERATOR_KEY);
        registry.add("security.keys.s6-report", () -> S6_KEY);
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;

    // دستورهای ACCEPTED نباید برای آزمون‌های دیگر (مثل worker جلسه ۱۰) باقی بمانند
    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM settlement_transfers WHERE idempotency_key LIKE 'atk-%'");
    }

    @Test
    void noKey_401_nothingStored() throws Exception {
        UUID id = UUID.randomUUID();
        mvc.perform(instruction(id, "1000", null)).andExpect(status().isUnauthorized());
        assertNotStored(id);
    }

    @Test
    void unknownKey_401_nothingStored() throws Exception {
        UUID id = UUID.randomUUID();
        mvc.perform(instruction(id, "1000", "not-a-real-key")).andExpect(status().isUnauthorized());
        assertNotStored(id);
    }

    @Test
    void operatorKeyCannotCreateInstruction_403() throws Exception {
        UUID id = UUID.randomUUID();
        mvc.perform(instruction(id, "1000", OPERATOR_KEY)).andExpect(status().isForbidden());
        assertNotStored(id);
    }

    @Test
    void bola_operatorKeyCannotReadTransfer_403_nothingLeaks() throws Exception {
        UUID id = UUID.randomUUID();
        mvc.perform(instruction(id, "1000", S3_KEY)).andExpect(status().isAccepted());
        mvc.perform(get("/api/v1/clearing-instructions/" + id).header("Authorization", "Bearer " + OPERATOR_KEY))
                .andExpect(status().isForbidden())
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(IBAN))));
    }

    @Test
    void reportWithoutKey401_withS3Key403() throws Exception {
        mvc.perform(get("/api/v1/settlement-reports")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/settlement-reports").header("Authorization", "Bearer " + S3_KEY))
                .andExpect(status().isForbidden());
    }

    @Test
    void s6TokenCanReadReports200_butCannotAccessClearing403() throws Exception {
        mvc.perform(get("/api/v1/settlement-reports").header("Authorization", "Bearer " + S6_KEY))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/settlement-reports/transactions").header("Authorization", "Bearer " + S6_KEY))
                .andExpect(status().isOk());
        UUID id = UUID.randomUUID();
        mvc.perform(instruction(id, "1000", S6_KEY)).andExpect(status().isForbidden());
        assertNotStored(id);
    }

    @Test
    void invalidAmounts_400_nothingStored() throws Exception {
        for (String amount : new String[]{"-1000", "0", "10.5", "\"1000\"", "9223372036854775808"}) {
            UUID id = UUID.randomUUID();
            mvc.perform(instruction(id, amount, S3_KEY)).andExpect(status().isBadRequest());
            assertNotStored(id);
        }
    }

    @Test
    void ibanWithWrongCheckDigits_400_nothingStored() throws Exception {
        UUID id = UUID.randomUUID();
        mvc.perform(post("/api/v1/clearing-instructions")
                        .header("Authorization", "Bearer " + S3_KEY)
                        .header("Idempotency-Key", "atk-" + id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(id, "1000", "IR440120000000000000000001")))
                .andExpect(status().isBadRequest());
        assertNotStored(id);
    }

    @Test
    void massAssignmentOfStatusIsIgnored() throws Exception {
        UUID id = UUID.randomUUID();
        String body = body(id, "1000", IBAN).replace("}", ",\"status\":\"SETTLED\"}");
        mvc.perform(post("/api/v1/clearing-instructions")
                        .header("Authorization", "Bearer " + S3_KEY)
                        .header("Idempotency-Key", "atk-" + id)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted());
        assertThat(jdbc.queryForObject("SELECT status FROM settlement_transfers WHERE id = ?", String.class, id))
                .isNotEqualTo("SETTLED");
    }

    @Test
    void oversizedBody_413() throws Exception {
        mvc.perform(post("/api/v1/clearing-instructions")
                        .header("Authorization", "Bearer " + S3_KEY)
                        .header("Idempotency-Key", "atk-big")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(new byte[2 * 1024 * 1024]))
                .andExpect(status().isPayloadTooLarge());
    }

    @Test
    void limitAboveMaximum_400() throws Exception {
        mvc.perform(get("/api/v1/settlement-reports/transactions?limit=100000")
                        .header("Authorization", "Bearer " + OPERATOR_KEY))
                .andExpect(status().isBadRequest());
    }

    @Test
    void reusedTransferIdWithDifferentAmountCannotOverwriteHistory_409() throws Exception {
        UUID id = UUID.randomUUID();
        mvc.perform(post("/api/v1/clearing-instructions")
                        .header("Authorization", "Bearer " + S3_KEY)
                        .header("Idempotency-Key", "atk-" + id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(id, "50000", IBAN)))
                .andExpect(status().isAccepted());

        mvc.perform(post("/api/v1/clearing-instructions")
                        .header("Authorization", "Bearer " + S3_KEY)
                        .header("Idempotency-Key", "atk-second-" + id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(id, "90000", IBAN)))
                .andExpect(status().isConflict());

        assertThat(jdbc.queryForObject("SELECT amount FROM settlement_transfers WHERE id = ?",
                Long.class, id)).isEqualTo(50000L);
    }

    @Test
    void unknownTransferIdAndFakeRtgsEndpointReturnProblemJson404() throws Exception {
        mvc.perform(get("/api/v1/clearing-instructions/" + UUID.randomUUID())
                        .header("Authorization", "Bearer " + S3_KEY))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));

        mvc.perform(post("/api/v1/rtgs/process")
                        .header("Authorization", "Bearer " + S3_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void invalidUuidAndDateReturnProblemJson400() throws Exception {
        mvc.perform(get("/api/v1/clearing-instructions/not-a-uuid")
                        .header("Authorization", "Bearer " + S3_KEY))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        mvc.perform(get("/api/v1/settlement-reports?date=not-a-date")
                        .header("Authorization", "Bearer " + OPERATOR_KEY))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void corsFromUnknownOriginIsNotAllowed() throws Exception {
        mvc.perform(get("/health").header("Origin", "https://evil.example"))
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
    }

    private MockHttpServletRequestBuilder instruction(UUID id, String amount, String key) {
        MockHttpServletRequestBuilder request = post("/api/v1/clearing-instructions")
                .header("Idempotency-Key", "atk-" + id)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(id, amount, IBAN));
        return key == null ? request : request.header("Authorization", "Bearer " + key);
    }

    private static String body(UUID id, String amount, String iban) {
        return "{\"transfer_id\":\"" + id + "\",\"dest_iban\":\"" + iban
                + "\",\"amount\":" + amount + ",\"currency\":\"IRR\"}";
    }

    private void assertNotStored(UUID id) {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM settlement_transfers WHERE id = ?", Integer.class, id))
                .isZero();
    }
}
