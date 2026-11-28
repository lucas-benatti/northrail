package com.northrail.ledger.domain.repository;

import com.northrail.ledger.domain.model.Transfer;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;
import java.util.UUID;

public interface TransferRepository extends JpaRepository<Transfer, UUID> {
    Optional<Transfer> findByIdempotencyKey(String idempotencyKey);

    @org.springframework.data.jpa.repository.Query("""
            SELECT t FROM Transfer t
            WHERE t.sourceAccountId IN :accountIds OR t.destinationAccountId IN :accountIds
            ORDER BY t.createdAt DESC
            """)
    java.util.List<Transfer> findByAccountIds(
            @org.springframework.data.repository.query.Param("accountIds") java.util.Collection<UUID> accountIds);
}