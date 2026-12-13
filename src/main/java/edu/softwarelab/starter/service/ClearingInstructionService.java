package edu.softwarelab.starter.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.softwarelab.starter.client.LedgerClient;
import edu.softwarelab.starter.dto.ClearingInstructionRequest;
import edu.softwarelab.starter.dto.ClearingInstructionResponse;
import edu.softwarelab.starter.entity.SettlementStatus;
import edu.softwarelab.starter.entity.SettlementTransfer;
import edu.softwarelab.starter.entity.SettlementType;
import edu.softwarelab.starter.exception.IdempotencyConflictException;
import edu.softwarelab.starter.exception.ResourceNotFoundException;
import edu.softwarelab.starter.exception.UpstreamException;
import edu.softwarelab.starter.exception.ValidationException;
import edu.softwarelab.starter.repository.SettlementTransferRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * سرویس مدیریت دستورات تسویه بیرونی (POST/GET /api/v1/clearing-instructions)
 * همراه با تضمین Idempotency-Key در جدول idempotency_keys در یک تراکنش واحد پایگاه‌داده.
 */
@Service
public class ClearingInstructionService {

    public static final String OPERATION_CREATE = "POST /api/v1/clearing-instructions";

    private static final Logger log = LoggerFactory.getLogger(ClearingInstructionService.class);
    private static final Pattern IRANIAN_IBAN = Pattern.compile("^IR[0-9]{24}$");
    private static final Set<String> SUPPORTED_TYPES = Set.of(
            SettlementType.RTGS,
            SettlementType.SATNA,
            SettlementType.PAYA,
            SettlementType.ACH
    );

    public record SubmissionResult(boolean replayed, int statusCode, String responseJson) {}

    private final SettlementTransferRepository transferRepository;
    private final IdempotencyKeyStore idempotencyKeyStore;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final LedgerClient ledgerClient;

    public ClearingInstructionService(
            SettlementTransferRepository transferRepository,
            IdempotencyKeyStore idempotencyKeyStore,
            ApplicationEventPublisher eventPublisher,
            ObjectMapper objectMapper,
            Clock clock,
            LedgerClient ledgerClient) {
        this.transferRepository = transferRepository;
        this.idempotencyKeyStore = idempotencyKeyStore;
        this.eventPublisher = eventPublisher;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.ledgerClient = ledgerClient;
    }

    @Transactional
    public SubmissionResult submitInstruction(
            ClearingInstructionRequest request,
            String idempotencyKey,
            String correlationId) {

        validateRequest(request, idempotencyKey);

        String trimmedKey = idempotencyKey.trim();
        String normalizedType = normalizeType(request.settlementType());
        String currency = normalizeCurrency(request.currency());
        String sourceIban = request.sourceIban() != null && !request.sourceIban().isBlank()
                ? request.sourceIban().trim()
                : null;
        String destIban = request.destinationIban().trim();
        String requestHash = computeRequestHash(
                request.transactionId(), sourceIban, destIban, request.amount(), currency, normalizedType);

        UUID txId = request.transactionId() != null ? request.transactionId() : UUID.randomUUID();
        IdempotencyKeyStore.ClaimOutcome claim = idempotencyKeyStore.tryClaim(
                trimmedKey, OPERATION_CREATE, requestHash, txId, correlationId);

        if (!claim.claimed()) {
            return new SubmissionResult(true, claim.statusCode(), claim.responseBodyJson());
        }

        if (transferRepository.existsById(txId)) {
            throw IdempotencyConflictException.transactionConflict(
                    trimmedKey, txId, correlationId,
                    "Transaction '" + txId + "' already exists with another Idempotency-Key");
        }

        Optional<SettlementTransfer> existingByTransferKey = transferRepository.findByIdempotencyKey(trimmedKey);
        if (existingByTransferKey.isPresent()) {
            throw IdempotencyConflictException.keyReused(
                    trimmedKey, txId, correlationId,
                    "Idempotency-Key '" + trimmedKey + "' already exists on another transfer");
        }

        OffsetDateTime now = OffsetDateTime.now(clock);
        String externalReference = "STL-" + txId.toString().substring(0, 8).toUpperCase(Locale.ROOT);

        SettlementTransfer transfer = new SettlementTransfer();
        transfer.setId(txId);
        transfer.setIdempotencyKey(trimmedKey);
        transfer.setRequestHash(requestHash);
        transfer.setCorrelationId(correlationId);
        transfer.setSourceIban(sourceIban);
        transfer.setDestinationIban(destIban);
        transfer.setAmount(request.amount());
        transfer.setCurrency(currency);
        transfer.setSettlementType(normalizedType);
        transfer.setStatus(SettlementStatus.ACCEPTED);
        transfer.setExternalReference(externalReference);
        transfer.setCreatedAt(now);

        SettlementTransfer saved = transferRepository.saveAndFlush(transfer);
        ClearingInstructionResponse responseDto = ClearingInstructionResponse.from(saved);
        String responseJson = serializeResponse(responseDto);

        int statusCode = 202;
        idempotencyKeyStore.complete(trimmedKey, OPERATION_CREATE, statusCode, responseJson);

        log.info("Clearing instruction accepted: instruction_id={}, ref={}, type={}, amount={}, X-Correlation-ID={}",
                saved.getId(), externalReference, normalizedType, saved.getAmount(), correlationId);

        eventPublisher.publishEvent(new ClearingInstructionAcceptedEvent(saved.getId(), correlationId));
        return new SubmissionResult(false, statusCode, responseJson);
    }

    @Transactional(readOnly = true)
    public ClearingInstructionResponse getInstruction(UUID id, String correlationId) {
        SettlementTransfer transfer = transferRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Clearing instruction '" + id + "' not found", correlationId));
        return ClearingInstructionResponse.from(transfer);
    }

    @Transactional(readOnly = true)
    public ClearingInstructionResponse getByIdempotencyKey(String idempotencyKey, String correlationId) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new ValidationException("idempotencyKey", "idempotencyKey must not be blank");
        }
        SettlementTransfer transfer = transferRepository.findByIdempotencyKey(idempotencyKey.trim())
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Clearing instruction for Idempotency-Key '" + idempotencyKey + "' not found",
                        correlationId));
        return ClearingInstructionResponse.from(transfer);
    }

    @Transactional(readOnly = true)
    public List<ClearingInstructionResponse> listRecent(int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 50));
        return transferRepository
                .findAll(PageRequest.of(0, safeLimit, Sort.by(Sort.Direction.DESC, "createdAt")))
                .stream()
                .map(ClearingInstructionResponse::from)
                .toList();
    }

    /**
     * ثبت سند تسویه و کارمزد در S2 (Ledger). در صورت Timeout، وضعیت ledger_status را روی UNKNOWN
     * نگه می‌دارد (نه شکست و نه جبران خودکار) تا بعداً با همان Idempotency-Key تعیین تکلیف شود.
     */
    public ClearingInstructionResponse syncLedgerEntry(UUID id, String suppliedKey, String correlationId) {
        SettlementTransfer transfer = transferRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Clearing instruction '" + id + "' not found", correlationId));

        String ledgerKey = (suppliedKey != null && !suppliedKey.isBlank())
                ? suppliedKey.trim()
                : "stl-ledger-" + id;

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("reference", id.toString());
        payload.put("external_reference", transfer.getExternalReference());
        payload.put("amount", transfer.getAmount());
        payload.put("currency", transfer.getCurrency());
        payload.put("destination_iban", transfer.getDestinationIban());

        try {
            ledgerClient.postSettlementEntry(ledgerKey, correlationId, payload);
            return updateLedgerStatus(id, "POSTED");
        } catch (UpstreamException ex) {
            if ("UPSTREAM_TIMEOUT".equals(ex.getCode())) {
                updateLedgerStatus(id, "UNKNOWN");
            }
            throw ex;
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    protected ClearingInstructionResponse updateLedgerStatus(UUID id, String ledgerStatus) {
        SettlementTransfer transfer = transferRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Clearing instruction '" + id + "' not found", null));
        transfer.setLedgerStatus(ledgerStatus);
        SettlementTransfer saved = transferRepository.save(transfer);
        return ClearingInstructionResponse.from(saved);
    }

    private String serializeResponse(ClearingInstructionResponse dto) {
        try {
            return objectMapper.writeValueAsString(dto);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize ClearingInstructionResponse", e);
        }
    }

    private static void validateRequest(ClearingInstructionRequest req, String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new ValidationException("Idempotency-Key", "Idempotency-Key header is required");
        }
        if (req == null) {
            throw new ValidationException("body", "Request body is required");
        }
        if (req.destinationIban() == null || !IRANIAN_IBAN.matcher(req.destinationIban().trim()).matches()) {
            throw new ValidationException("destination_iban", "destination_iban must match ^IR[0-9]{24}$");
        }
        if (req.sourceIban() != null && !req.sourceIban().isBlank()
                && !IRANIAN_IBAN.matcher(req.sourceIban().trim()).matches()) {
            throw new ValidationException("source_iban", "source_iban must match ^IR[0-9]{24}$");
        }
        if (req.amount() == null || req.amount() <= 0) {
            throw new ValidationException("amount", "amount must be a positive integer");
        }
        String currency = normalizeCurrency(req.currency());
        if (!"IRR".equals(currency)) {
            throw new ValidationException("currency", "Only IRR currency is supported");
        }
        String type = normalizeType(req.settlementType());
        if (!SUPPORTED_TYPES.contains(type)) {
            throw new ValidationException("settlement_type", "Unsupported settlement_type: " + type);
        }
    }

    private static String normalizeCurrency(String currency) {
        return (currency == null || currency.isBlank()) ? "IRR" : currency.trim().toUpperCase(Locale.ROOT);
    }

    private static String normalizeType(String settlementType) {
        return (settlementType == null || settlementType.isBlank())
                ? SettlementType.RTGS
                : settlementType.trim().toUpperCase(Locale.ROOT);
    }

    static String computeRequestHash(
            UUID transactionId,
            String sourceIban,
            String destinationIban,
            Long amount,
            String currency,
            String settlementType) {
        String canonical = String.join("|",
                transactionId != null ? transactionId.toString() : "",
                sourceIban != null ? sourceIban : "",
                destinationIban != null ? destinationIban : "",
                amount != null ? amount.toString() : "",
                currency != null ? currency : "",
                settlementType != null ? settlementType : "");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
