package edu.softwarelab.starter.controller;

import edu.softwarelab.starter.dto.RtgsRequest;
import edu.softwarelab.starter.entity.RtgsStatus;
import edu.softwarelab.starter.entity.RtgsTransaction;
import edu.softwarelab.starter.exception.ValidationException;
import edu.softwarelab.starter.validation.Iban;
import edu.softwarelab.starter.service.RtgsProcessorService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/rtgs")
public class RtgsController {

    private final RtgsProcessorService processorService;

    public RtgsController(RtgsProcessorService processorService) {
        this.processorService = processorService;
    }

    @PostMapping("/process")
    public ResponseEntity<RtgsTransaction> processTransaction(@RequestBody RtgsRequest request) {
        validate(request);
        RtgsTransaction result = processorService.process(request);

        if (result.getStatus() == RtgsStatus.FAILED) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(result);
        }

        return ResponseEntity.ok(result);
    }

    /** ورودی بدشکل پیش از هر ثبتی با 400 رد می‌شود؛ پیام مقدار ورودی را تکرار نمی‌کند. */
    private static void validate(RtgsRequest request) {
        if (request.transactionId() == null || !request.transactionId().matches("[A-Za-z0-9._-]{1,64}")) {
            throw new ValidationException("transactionId", "transactionId has an invalid format");
        }
        if (request.amount() == null || request.amount().signum() <= 0) {
            throw new ValidationException("amount", "amount must be a positive integer");
        }
        if (!Iban.isValid(request.sourceIban())) {
            throw new ValidationException("sourceIban", "sourceIban is not a valid IBAN");
        }
        if (!Iban.isValid(request.destinationIban())) {
            throw new ValidationException("destinationIban", "destinationIban is not a valid IBAN");
        }
        if (request.description() != null && request.description().length() > 255) {
            throw new ValidationException("description", "description is too long");
        }
    }
}