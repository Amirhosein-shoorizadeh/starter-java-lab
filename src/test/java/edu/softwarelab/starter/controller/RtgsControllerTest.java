package edu.softwarelab.starter.controller;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@org.springframework.test.context.TestPropertySource(properties = "security.keys.s3-clearing=test-only-s3")
public class RtgsControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    public void testProcessRtgs_SuccessPath() throws Exception {
        // مسیر موفق: مبلغ و شبای معتبر
        String validPayload = """
                {
                  "transactionId": "tx-2001",
                  "sourceIban": "IR430120000000000000000001",
                  "destinationIban": "IR160120000000000000000002",
                  "amount": 50000,
                  "description": "Valid transfer"
                }
                """;

        mockMvc.perform(post("/api/v1/rtgs/process")
                        .header("Authorization", "Bearer test-only-s3")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validPayload.replace("tx-2001", "tx-" + java.util.UUID.randomUUID())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"));
    }

    @Test
    public void testProcessRtgs_ErrorPath_ProblemDetails() throws Exception {
        // مسیر خطا: مبلغ کمتر از حد مجاز
        String invalidPayload = """
                {
                  "transactionId": "tx-2002",
                  "sourceIban": "IR430120000000000000000001",
                  "destinationIban": "IR160120000000000000000002",
                  "amount": 5000,
                  "description": "Invalid amount"
                }
                """;

        // بررسی اینکه کد 400 برگردد و ساختار خطا Problem Details باشد
        mockMvc.perform(post("/api/v1/rtgs/process")
                        .header("Authorization", "Bearer test-only-s3")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invalidPayload.replace("tx-2002", "tx-" + java.util.UUID.randomUUID())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.failureReason").isNotEmpty());
    }
}