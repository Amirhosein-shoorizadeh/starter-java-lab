package edu.softwarelab.starter.dto;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ExecuteExternalTransferTest {

    @Test
    void testDtoSerializationAndDeserialization() throws Exception {
        // تنظیمات ObjectMapper برای پشتیبانی از تاریخ و زمان (OffsetDateTime)
        ObjectMapper mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());

        // ساخت یک شیء نمونه
        ExecuteExternalTransfer dto = new ExecuteExternalTransfer();
        UUID messageId = UUID.randomUUID();
        dto.setMessageId(messageId);
        dto.setTransactionId(UUID.randomUUID());
        dto.setOccurredAt(OffsetDateTime.now());

        ExecuteExternalTransfer.TransferData data = new ExecuteExternalTransfer.TransferData();
        data.setAmount(2500000L);
        data.setDestIban("IR430120000000000000000001");
        dto.setData(data);

        // تبدیل شیء به رشته JSON (Serialization)
        String json = mapper.writeValueAsString(dto);

        // بررسی وجود کلیدهای استاندارد در رشته JSON
        assertTrue(json.contains("\"message_id\""));
        assertTrue(json.contains("\"dest_iban\""));
        assertTrue(json.contains("\"IR430120000000000000000001\""));

        // تبدیل مجدد JSON به شیء جاوا (Deserialization)
        ExecuteExternalTransfer deserializedDto = mapper.readValue(json, ExecuteExternalTransfer.class);

        // بررسی صحت مقادیر نگاشت‌شده
        assertEquals(messageId, deserializedDto.getMessageId());
        assertNotNull(deserializedDto.getData());
        assertEquals(2500000L, deserializedDto.getData().getAmount());
    }

    @Test
    void testSettlementTypeDeserializesFromDataOrEnvelope() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());

        String nestedTypeJson = """
                {
                  "message_id": "94136c46-c6f0-4538-9f19-9d57b0b5feed",
                  "transaction_id": "2c4b5314-a624-4a95-a103-b12362e74073",
                  "correlation_id": "28759054-eb04-42c9-84ba-1d9d78872837",
                  "data": {
                    "dest_iban": "IR430120000000000000000001",
                    "amount": 2500000,
                    "currency": "IRR",
                    "settlement_type": "ACH"
                  }
                }
                """;
        ExecuteExternalTransfer nested = mapper.readValue(nestedTypeJson, ExecuteExternalTransfer.class);
        assertEquals("ACH", nested.resolveSettlementType());

        String envelopeTypeJson = """
                {
                  "message_id": "94136c46-c6f0-4538-9f19-9d57b0b5feed",
                  "transaction_id": "2c4b5314-a624-4a95-a103-b12362e74073",
                  "correlation_id": "28759054-eb04-42c9-84ba-1d9d78872837",
                  "settlement_type": "RTGS",
                  "data": {
                    "dest_iban": "IR430120000000000000000001",
                    "amount": 2500000,
                    "currency": "IRR"
                  }
                }
                """;
        ExecuteExternalTransfer envelope = mapper.readValue(envelopeTypeJson, ExecuteExternalTransfer.class);
        assertEquals("RTGS", envelope.resolveSettlementType());
    }
}