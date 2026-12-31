package edu.softwarelab.starter.controller;

import edu.softwarelab.starter.repository.SettlementTransferRepository;
import edu.softwarelab.starter.service.ClearingInstructionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Optional;
import java.util.UUID;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(ClearingInstructionController.class)
@TestPropertySource(properties = {
        "security.keys.s3-clearing=test-only-s3",
        "spring.jackson.deserialization.accept-float-as-int=false"
})
class ClearingInstructionControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private ClearingInstructionService instructions;

    @MockBean
    private SettlementTransferRepository transfers;

    @Test
    void unknownTransferReturnsProblemJson404WithBody() throws Exception {
        UUID id = UUID.randomUUID();
        when(transfers.findById(id)).thenReturn(Optional.empty());

        mockMvc.perform(get("/api/v1/clearing-instructions/" + id)
                        .header("Authorization", "Bearer test-only-s3"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("NOT_FOUND"))
                .andExpect(jsonPath("$.status").value(404));
    }

    @Test
    void invalidUuidReturnsProblemJson400() throws Exception {
        mockMvc.perform(get("/api/v1/clearing-instructions/not-a-uuid")
                        .header("Authorization", "Bearer test-only-s3"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void decimalAmountIsRejectedWith400() throws Exception {
        UUID id = UUID.randomUUID();
        mockMvc.perform(post("/api/v1/clearing-instructions")
                        .header("Authorization", "Bearer test-only-s3")
                        .header("Idempotency-Key", "idem-" + id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "transfer_id": "%s",
                                  "dest_iban": "IR430120000000000000000001",
                                  "amount": 1.7,
                                  "currency": "IRR"
                                }
                                """.formatted(id)))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }
}
