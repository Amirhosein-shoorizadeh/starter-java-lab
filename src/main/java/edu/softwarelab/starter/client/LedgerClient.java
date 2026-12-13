package edu.softwarelab.starter.client;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.softwarelab.starter.resilience.ResilientHttpExecutor;
import edu.softwarelab.starter.resilience.ResilientHttpExecutor.HttpExecutionResult;
import edu.softwarelab.starter.resilience.UpstreamResilienceProperties;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * کلاینت HTTP ثبت سند تسویه و کارمزد در S2 (Ledger) با Timeout، Retry و Idempotency-Key ثابت.
 */
@Component
public class LedgerClient {

    public static final String DESTINATION_NAME = "S2-ledger";

    private final ResilientHttpExecutor executor;
    private final UpstreamResilienceProperties properties;
    private final ObjectMapper objectMapper;

    public LedgerClient(
            ResilientHttpExecutor executor,
            UpstreamResilienceProperties properties,
            ObjectMapper objectMapper) {
        this.executor = executor;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public boolean isEnabled() {
        return properties.getLedger().isEnabled();
    }

    public HttpExecutionResult postSettlementEntry(
            String idempotencyKey,
            String correlationId,
            Map<String, Object> entryRequest) {
        String body;
        try {
            body = objectMapper.writeValueAsString(entryRequest);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize ledger entry request", e);
        }

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Idempotency-Key", idempotencyKey);
        return executor.postJson(
                DESTINATION_NAME,
                properties.getLedger(),
                null,
                body,
                headers,
                correlationId);
    }
}
