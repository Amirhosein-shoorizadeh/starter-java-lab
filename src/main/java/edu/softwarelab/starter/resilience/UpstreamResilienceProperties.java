package edu.softwarelab.starter.resilience;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * تنظیمات Timeout و Retry تماس‌های HTTP بیرونی (S3 Webhook و S2 Ledger) از متغیرهای محیطی.
 */
@Component
@ConfigurationProperties(prefix = "resilience")
public class UpstreamResilienceProperties {

    private UpstreamConfig s3 = UpstreamConfig.defaultS3();
    private UpstreamConfig ledger = UpstreamConfig.defaultLedger();

    public UpstreamConfig getS3() {
        return s3;
    }

    public void setS3(UpstreamConfig s3) {
        this.s3 = s3;
    }

    public UpstreamConfig getLedger() {
        return ledger;
    }

    public void setLedger(UpstreamConfig ledger) {
        this.ledger = ledger;
    }

    public static class UpstreamConfig {
        private boolean enabled = true;
        private String baseUrl;
        private String path;
        private long connectTimeoutMs = 300;
        private long timeoutMs = 700;
        private int maxAttempts = 3;
        private long retryInitialDelayMs = 200;
        private long retryMaxDelayMs = 400;

        public static UpstreamConfig defaultS3() {
            UpstreamConfig c = new UpstreamConfig();
            c.enabled = true;
            c.baseUrl = "http://localhost:8083";
            c.path = "/api/v1/settlement-callbacks";
            c.connectTimeoutMs = 300;
            c.timeoutMs = 700;
            c.maxAttempts = 3;
            c.retryInitialDelayMs = 200;
            c.retryMaxDelayMs = 400;
            return c;
        }

        public static UpstreamConfig defaultLedger() {
            UpstreamConfig c = new UpstreamConfig();
            c.enabled = false;
            c.baseUrl = "http://localhost:8082";
            c.path = "/api/v1/entries";
            c.connectTimeoutMs = 300;
            c.timeoutMs = 700;
            c.maxAttempts = 3;
            c.retryInitialDelayMs = 200;
            c.retryMaxDelayMs = 400;
            return c;
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public String getPath() {
            return path;
        }

        public void setPath(String path) {
            this.path = path;
        }

        public long getConnectTimeoutMs() {
            return connectTimeoutMs;
        }

        public void setConnectTimeoutMs(long connectTimeoutMs) {
            this.connectTimeoutMs = connectTimeoutMs;
        }

        public long getTimeoutMs() {
            return timeoutMs;
        }

        public void setTimeoutMs(long timeoutMs) {
            this.timeoutMs = timeoutMs;
        }

        public int getMaxAttempts() {
            return maxAttempts;
        }

        public void setMaxAttempts(int maxAttempts) {
            this.maxAttempts = maxAttempts;
        }

        public long getRetryInitialDelayMs() {
            return retryInitialDelayMs;
        }

        public void setRetryInitialDelayMs(long retryInitialDelayMs) {
            this.retryInitialDelayMs = retryInitialDelayMs;
        }

        public long getRetryMaxDelayMs() {
            return retryMaxDelayMs;
        }

        public void setRetryMaxDelayMs(long retryMaxDelayMs) {
            this.retryMaxDelayMs = retryMaxDelayMs;
        }
    }
}
