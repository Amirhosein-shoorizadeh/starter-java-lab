package edu.softwarelab.starter.controller;

import edu.softwarelab.starter.dto.ClearingInstructionRequest;
import edu.softwarelab.starter.dto.ClearingInstructionResponse;
import edu.softwarelab.starter.dto.ClearingInstructionStatus;
import edu.softwarelab.starter.entity.SettlementStatus;
import edu.softwarelab.starter.entity.SettlementTransfer;
import edu.softwarelab.starter.repository.SettlementTransferRepository;
import edu.softwarelab.starter.service.ClearingInstructionService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/clearing-instructions")
public class ClearingInstructionController {

    private final ClearingInstructionService instructions;
    private final SettlementTransferRepository transfers;

    public ClearingInstructionController(ClearingInstructionService instructions,
                                         SettlementTransferRepository transfers) {
        this.instructions = instructions;
        this.transfers = transfers;
    }

    @PostMapping
    public ResponseEntity<ClearingInstructionResponse> create(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader(value = "X-Correlation-ID", required = false) String correlationId,
            @Valid @RequestBody ClearingInstructionRequest request) {
        UUID id = instructions.create(request, idempotencyKey, correlationId);
        return ResponseEntity.accepted().body(new ClearingInstructionResponse(id, id, SettlementStatus.ACCEPTED));
    }

    @GetMapping("/{transferId}")
    public ResponseEntity<?> get(@PathVariable UUID transferId) {
        return transfers.findById(transferId)
                .<ResponseEntity<?>>map(t -> ResponseEntity.ok(toStatus(t)))
                .orElseGet(() -> {
                    ProblemDetail body = ProblemDetail.forStatusAndDetail(
                            HttpStatus.NOT_FOUND, "Clearing instruction was not found.");
                    body.setTitle("Not Found");
                    body.setProperty("code", "NOT_FOUND");
                    return ResponseEntity.status(HttpStatus.NOT_FOUND)
                            .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                            .body(body);
                });
    }

    private static ClearingInstructionStatus toStatus(SettlementTransfer transfer) {
        return new ClearingInstructionStatus(transfer.getId(), transfer.getStatus(), transfer.getDestinationIban(),
                transfer.getAmount(), transfer.getCurrency(), transfer.getFailureCode(), transfer.getFailureReason());
    }
}
