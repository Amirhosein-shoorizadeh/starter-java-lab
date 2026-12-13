package edu.softwarelab.starter.controller;

import edu.softwarelab.starter.dto.ClearingInstructionRequest;
import edu.softwarelab.starter.dto.ClearingInstructionResponse;
import edu.softwarelab.starter.service.ClearingInstructionService;
import edu.softwarelab.starter.service.ClearingInstructionService.SubmissionResult;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * کنترلر دستور تسویه‌ی بیرونی (Clearing Instructions) با پشتیبانی از Idempotency-Key (GEN-07)
 * و استعلام وضعیت برای فرانت‌اند و سرویس‌های همسایه.
 */
@CrossOrigin(origins = "*")
@RestController
@RequestMapping("/api/v1/clearing-instructions")
public class ClearingInstructionController {

    private final ClearingInstructionService service;

    public ClearingInstructionController(ClearingInstructionService service) {
        this.service = service;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> createInstruction(
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestHeader(value = "X-Correlation-ID", required = false) String correlationIdHeader,
            @RequestBody(required = false) ClearingInstructionRequest request) {

        String correlationId = resolveCorrelationId(correlationIdHeader);
        SubmissionResult result = service.submitInstruction(request, idempotencyKey, correlationId);

        return ResponseEntity
                .status(result.statusCode())
                .header("X-Correlation-ID", correlationId)
                .header("Idempotency-Replayed", String.valueOf(result.replayed()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(result.responseJson());
    }

    @GetMapping(value = "/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ClearingInstructionResponse> getInstruction(
            @PathVariable("id") UUID id,
            @RequestHeader(value = "X-Correlation-ID", required = false) String correlationIdHeader) {
        String correlationId = resolveCorrelationId(correlationIdHeader);
        return ResponseEntity.ok()
                .header("X-Correlation-ID", correlationId)
                .body(service.getInstruction(id, correlationId));
    }

    @GetMapping(value = "/by-key/{key}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ClearingInstructionResponse> getByIdempotencyKey(
            @PathVariable("key") String key,
            @RequestHeader(value = "X-Correlation-ID", required = false) String correlationIdHeader) {
        String correlationId = resolveCorrelationId(correlationIdHeader);
        return ResponseEntity.ok()
                .header("X-Correlation-ID", correlationId)
                .body(service.getByIdempotencyKey(key, correlationId));
    }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<List<ClearingInstructionResponse>> listRecent(
            @RequestParam(value = "limit", defaultValue = "20") int limit) {
        return ResponseEntity.ok(service.listRecent(limit));
    }

    @PostMapping(value = "/{id}/ledger-entries", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ClearingInstructionResponse> syncLedgerEntry(
            @PathVariable("id") UUID id,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestHeader(value = "X-Correlation-ID", required = false) String correlationIdHeader) {
        String correlationId = resolveCorrelationId(correlationIdHeader);
        return ResponseEntity.ok()
                .header("X-Correlation-ID", correlationId)
                .body(service.syncLedgerEntry(id, idempotencyKey, correlationId));
    }

    private static String resolveCorrelationId(String headerValue) {
        if (headerValue != null && !headerValue.isBlank()) {
            return headerValue.trim();
        }
        return UUID.randomUUID().toString();
    }
}
