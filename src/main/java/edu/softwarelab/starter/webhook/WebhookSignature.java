// Webhook signing (S5) and verification (S3), Java 17+. Header format from appendix C:
//   X-LabBank-Signature: t=<unix-seconds>,v1=<hex HMAC-SHA256 of "<t>.<raw body>">
// Verify against the RAW body bytes: in Spring take @RequestBody byte[] (or String) and parse JSON
// yourself after verification; re-serialized JSON will not match the signature.
package edu.softwarelab.starter.webhook;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

public final class WebhookSignature {

    public static final Duration TOLERANCE = Duration.ofMinutes(5);   // PAY-NFR-03

    public enum Result { OK, MALFORMED, EXPIRED, BAD_SIGNATURE }

    private static String compute(byte[] secret, long ts, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            mac.update((ts + ".").getBytes(StandardCharsets.UTF_8));
            mac.update(body);
            return HexFormat.of().formatHex(mac.doFinal());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static String sign(byte[] secret, byte[] body, Instant now) {
        long ts = now.getEpochSecond();
        return "t=" + ts + ",v1=" + compute(secret, ts, body);
    }

    /** secrets may contain two keys during rotation. */
    public static Result verify(String header, byte[] body, Instant now, byte[]... secrets) {
        if (header == null) return Result.MALFORMED;
        long ts = 0;
        List<String> sigs = new ArrayList<>();
        for (String part : header.split(",")) {
            String[] kv = part.trim().split("=", 2);
            if (kv.length != 2) return Result.MALFORMED;
            if (kv[0].equals("t")) {
                try { ts = Long.parseLong(kv[1]); } catch (NumberFormatException e) { return Result.MALFORMED; }
            } else if (kv[0].equals("v1")) {
                sigs.add(kv[1]);
            }
        }
        if (ts == 0 || sigs.isEmpty()) return Result.MALFORMED;
        Duration age = Duration.between(Instant.ofEpochSecond(ts), now).abs();
        if (age.compareTo(TOLERANCE) > 0) return Result.EXPIRED;
        for (byte[] secret : secrets) {
            byte[] expected = compute(secret, ts, body).getBytes(StandardCharsets.UTF_8);
            for (String s : sigs) {
                if (MessageDigest.isEqual(expected, s.getBytes(StandardCharsets.UTF_8))) {   // constant time
                    return Result.OK;
                }
            }
        }
        return Result.BAD_SIGNATURE;
    }

    private WebhookSignature() { }
}
// After OK, deduplicate X-LabBank-Event-Id (unique insert); a repeat returns 200 without side effects.
