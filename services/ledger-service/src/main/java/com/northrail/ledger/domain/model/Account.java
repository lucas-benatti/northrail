package com.northrail.ledger.domain.model;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "accounts")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
@Builder
public class Account {

    @Id
    private UUID id;

    @Column(name = "account_number", nullable = false, unique = true, length = 20)
    private String accountNumber;

    @Column(name = "owner_name", nullable = false, length = 150)
    private String ownerName;

    @Column(name = "owner_subject", nullable = false, length = 128)
    private String ownerSubject;

    @Column(nullable = false, length = 3)
    private String currency;

    @Column(name = "ledger_balance", nullable = false, precision = 19, scale = 4)
    private BigDecimal ledgerBalance;

    @Column(name = "available_balance", nullable = false, precision = 19, scale = 4)
    private BigDecimal availableBalance;

    @Column(nullable = false, length = 20)
    private String status;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public void reserveFunds(BigDecimal amount) {
        if (this.availableBalance.compareTo(amount) < 0) {
            throw new IllegalStateException("Insufficient available balance for account: " + this.id);
        }
        this.availableBalance = this.availableBalance.subtract(amount);
        this.updatedAt = Instant.now();
    }

    public void confirmDebit(BigDecimal amount) {
        this.ledgerBalance = this.ledgerBalance.subtract(amount);
        this.updatedAt = Instant.now();
    }

    public void creditSettled(BigDecimal amount) {
        this.availableBalance = this.availableBalance.add(amount);
        this.ledgerBalance = this.ledgerBalance.add(amount);
        this.updatedAt = Instant.now();
    }

    public void releaseHold(BigDecimal amount) {
        this.availableBalance = this.availableBalance.add(amount);
        this.updatedAt = Instant.now();
    }
}