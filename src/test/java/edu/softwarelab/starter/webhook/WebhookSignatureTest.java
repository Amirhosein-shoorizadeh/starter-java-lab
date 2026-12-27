// JUnit 5 tests for WebhookSignature (same cases as the Go version, plus the shared test vector).
// Put it under src/test/java in the same package as WebhookSignature.
package edu.softwarelab.starter.webhook;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class WebhookSignatureTest {

    private static final byte[] KEY = "test-only-key".getBytes(StandardCharsets.UTF_8);
    private static final Instant NOW = Instant.ofEpochSecond(1_791_619_051L);
    private static final byte[] BODY =
            "{\"transfer_id\":\"0192a7e5-1f20-7d4b-8c55-6a3e9b2d4f01\",\"status\":\"SETTLED\"}"
                    .getBytes(StandardCharsets.UTF_8);

    private final String good = WebhookSignature.sign(KEY, BODY, NOW);

    @Test
    void valid() {
        assertEquals(WebhookSignature.Result.OK, WebhookSignature.verify(good, BODY, NOW, KEY));
    }

    @Test
    void tamperedBody() {
        byte[] tampered = new String(BODY, StandardCharsets.UTF_8).replace("SETTLED", "REJECTED")
                .getBytes(StandardCharsets.UTF_8);
        assertEquals(WebhookSignature.Result.BAD_SIGNATURE, WebhookSignature.verify(good, tampered, NOW, KEY));
    }

    @Test
    void wrongKey() {
        assertEquals(WebhookSignature.Result.BAD_SIGNATURE,
                WebhookSignature.verify(good, BODY, NOW, "other".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void oldTimestamp() {
        assertEquals(WebhookSignature.Result.EXPIRED,
                WebhookSignature.verify(good, BODY, NOW.plus(Duration.ofMinutes(6)), KEY));
    }

    @Test
    void futureTimestamp() {
        assertEquals(WebhookSignature.Result.EXPIRED,
                WebhookSignature.verify(good, BODY, NOW.minus(Duration.ofMinutes(6)), KEY));
    }

    @Test
    void missingHeaderOrV1() {
        assertEquals(WebhookSignature.Result.MALFORMED, WebhookSignature.verify(null, BODY, NOW, KEY));
        assertEquals(WebhookSignature.Result.MALFORMED, WebhookSignature.verify("t=1791619051", BODY, NOW, KEY));
    }

    @Test
    void rotationOldKeyStillAccepted() {
        assertEquals(WebhookSignature.Result.OK, WebhookSignature.verify(good, BODY, NOW,
                "new-key".getBytes(StandardCharsets.UTF_8), KEY));
    }

    @Test
    void sharedTestVector() {
        byte[] secret = "9f2c4be1a07d3e58c6b1f40a2e9d7c35b8a61f0e4d2c9b7a5e3f1d0c8b6a4e2f" // gitleaks:allow
                .getBytes(StandardCharsets.UTF_8);
        byte[] body = ("{\"message_id\":\"21d29d58-73ba-4fbe-bb6d-17ed19565c71\",\"outcome\":\"APPLIED\","
                + "\"data\":{\"status\":\"SETTLED\",\"amount\":2500000}}").getBytes(StandardCharsets.UTF_8);
        assertEquals("t=1797845100,v1=0be4c7d0a63586c93a9b271b604aac5c8f1bb8f5ef927250c0c66c02c334038d",
                WebhookSignature.sign(secret, body, Instant.ofEpochSecond(1797845100L)));
    }
}
