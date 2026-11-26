package com.northrail.fraud.domain;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public interface TransferEvaluationRepository extends JpaRepository<TransferEvaluation, UUID> {

    @Query("""
            SELECT COALESCE(SUM(e.amount), 0)
            FROM TransferEvaluation e
            WHERE e.sourceAccountId = :accountId
              AND e.decision = 'APPROVED'
              AND e.evaluatedAt >= :windowStart
            """)
    BigDecimal sumApprovedAmountSince(@Param("accountId") UUID accountId,
                                      @Param("windowStart") Instant windowStart);
}