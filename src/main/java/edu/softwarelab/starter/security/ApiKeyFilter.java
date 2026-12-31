package edu.softwarelab.starter.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * هویت و دسترسی همه‌ی مسیرهای /api. هر صداکننده کلید جدا دارد و فقط هش SHA-256 آن در حافظه می‌ماند.
 * بدون کلید یا کلید ناشناخته: 401. کلید معتبر بدون اجازه: 403. اگر کلیدی تنظیم نشده باشد، رد می‌شود.
 */
@Component
@Order(1)
public class ApiKeyFilter extends OncePerRequestFilter {

    enum Caller { S3, OPERATOR, S6 }

    private static final Logger log = LoggerFactory.getLogger(ApiKeyFilter.class);
    private static final String REPORTS = "/api/v1/settlement-reports";

    private final byte[] s3Hash;
    private final byte[] operatorHash;
    private final byte[] s6Hash;

    public ApiKeyFilter(@Value("${security.keys.s3-clearing:}") String s3Key,
                        @Value("${security.keys.operator-report:}") String operatorKey,
                        @Value("${security.keys.s6-report:}") String s6Key) {
        this.s3Hash = s3Key.isBlank() ? null : sha256(s3Key);
        this.operatorHash = operatorKey.isBlank() ? null : sha256(operatorKey);
        this.s6Hash = s6Key.isBlank() ? null : sha256(s6Key);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = UrlPathHelper.defaultInstance.getPathWithinApplication(request);
        String servletPath = request.getServletPath();
        if (!isApi(path) && !isApi(servletPath)) {
            chain.doFilter(request, response);
            return;
        }
        Caller caller = authenticate(request.getHeader("Authorization"));
        if (caller == null) {
            log.warn("Rejected request without a valid service key: method={}", request.getMethod());
            reject(response, 401, "Unauthorized", "UNAUTHORIZED", "Valid credentials are required.");
            return;
        }
        if (!isAuthorized(caller, path, request.getMethod())) {
            log.warn("Forbidden request: caller={} method={} path={}", caller, request.getMethod(), path);
            reject(response, 403, "Forbidden", "FORBIDDEN", "This caller is not allowed to use this endpoint.");
            return;
        }
        chain.doFilter(request, response);
    }

    private static boolean isAuthorized(Caller caller, String path, String method) {
        boolean reportPath = path.equals(REPORTS) || path.startsWith(REPORTS + "/");
        if (reportPath) {
            return caller == Caller.OPERATOR
                    || (caller == Caller.S6 && "GET".equalsIgnoreCase(method));
        }
        return caller == Caller.S3;
    }

    private static boolean isApi(String path) {
        return path != null && (path.equals("/api") || path.startsWith("/api/"));
    }

    private Caller authenticate(String header) {
        if (header == null || !header.startsWith("Bearer ")) return null;
        byte[] presented = sha256(header.substring("Bearer ".length()));
        if (s3Hash != null && MessageDigest.isEqual(s3Hash, presented)) return Caller.S3;
        if (operatorHash != null && MessageDigest.isEqual(operatorHash, presented)) return Caller.OPERATOR;
        if (s6Hash != null && MessageDigest.isEqual(s6Hash, presented)) return Caller.S6;
        return null;
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void reject(HttpServletResponse response, int status, String title, String code, String detail)
            throws IOException {
        response.setStatus(status);
        if (status == 401) response.setHeader("WWW-Authenticate", "Bearer");
        response.setContentType("application/problem+json");
        response.getWriter().write("{\"type\":\"about:blank\",\"title\":\"" + title + "\",\"status\":" + status
                + ",\"detail\":\"" + detail + "\",\"code\":\"" + code + "\"}");
    }
}
