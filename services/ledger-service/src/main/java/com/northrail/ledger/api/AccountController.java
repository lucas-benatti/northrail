package com.northrail.ledger.api;

import com.northrail.ledger.domain.model.Account;
import com.northrail.ledger.domain.repository.AccountRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/v1/accounts")
@RequiredArgsConstructor
public class AccountController {

    private final AccountRepository accountRepository;

    public record CreateAccountRequest(
            @NotBlank String accountNumber,
            @NotBlank String ownerName,
            @NotBlank String ownerSubject,
            @NotNull @DecimalMin("0.00") BigDecimal initialBalance
    ) {}

    @PostMapping
    public ResponseEntity<Account> createAccount(@RequestBody @Valid CreateAccountRequest request) {
        Instant now = Instant.now();
        BigDecimal balance = request.initialBalance().setScale(4, RoundingMode.HALF_EVEN);
        Account account = Account.builder()
                .id(UUID.randomUUID())
                .accountNumber(request.accountNumber())
                .ownerName(request.ownerName())
                .ownerSubject(request.ownerSubject())
                .currency("CAD")
                .ledgerBalance(balance)
                .availableBalance(balance)
                .status("ACTIVE")
                .createdAt(now)
                .updatedAt(now)
                .build();
        return ResponseEntity.status(HttpStatus.CREATED).body(accountRepository.save(account));
    }

    @GetMapping
    public List<Account> listAccounts(@AuthenticationPrincipal Jwt jwt, Authentication authentication) {
        boolean isPrivileged = authentication.getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals("ROLE_ADMIN") || a.getAuthority().equals("ROLE_FRAUD_ANALYST"));

        if (isPrivileged) {
            return accountRepository.findAll();
        }
        return accountRepository.findByOwnerSubject(jwt.getSubject());
    }
}