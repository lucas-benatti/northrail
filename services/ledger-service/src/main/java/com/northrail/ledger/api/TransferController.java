package com.northrail.ledger.api;

import com.northrail.ledger.application.dto.CreateTransferRequest;
import com.northrail.ledger.application.dto.TransferResponse;
import com.northrail.ledger.application.service.TransferService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/transfers")
@RequiredArgsConstructor
@Validated
public class TransferController {

    private final TransferService transferService;

    @PostMapping
    public ResponseEntity<TransferResponse> initiateTransfer(
            @AuthenticationPrincipal Jwt jwt,
            @RequestHeader("Idempotency-Key") @NotBlank String idempotencyKey,
            @RequestBody @Valid CreateTransferRequest request) {
        try {
            TransferResponse response = transferService.initiateTransfer(idempotencyKey, jwt.getSubject(), request);
            return ResponseEntity.status(HttpStatus.ACCEPTED).body(response);
        } catch (DataIntegrityViolationException ex) {
            return transferService.findExistingTransfer(idempotencyKey)
                    .map(existing -> ResponseEntity.status(HttpStatus.ACCEPTED).body(existing))
                    .orElseThrow(() -> ex);
        }
    }

    @GetMapping
    public ResponseEntity<java.util.List<TransferResponse>> listMyTransfers(@AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.ok(transferService.listTransfersForUser(jwt.getSubject()));
    }

    @GetMapping("/{id}")
    public ResponseEntity<TransferResponse> getTransfer(@PathVariable java.util.UUID id) {
        return ResponseEntity.ok(transferService.getTransfer(id));
    }
}