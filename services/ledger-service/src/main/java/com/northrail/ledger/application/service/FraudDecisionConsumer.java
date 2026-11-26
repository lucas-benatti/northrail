package com.northrail.ledger.application.service;

import com.northrail.ledger.config.KafkaAndSchedulingConfig;
import com.northrail.ledger.domain.model.*;
import com.northrail.ledger.domain.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Component
@RequiredArgsConstructor
@Slf4j
public class FraudDecisionConsumer {

    private final ProcessedEventRepository processedEventRepository;
    private final TransferRepository transferRepository;
    private final AccountRepository accountRepository;
    private final LedgerEntryRepository ledgerEntryRepository;
    private final ObjectMapper objectMapper;

    public record FraudDecisionEvent(
            UUID eventId,
            UUID transferId,
            UUID sourceAccountId,
            String decision,
            String reason,
            Instant decidedAt
    ) {}

    @KafkaListener(topics = KafkaAndSchedulingConfig.TOPIC_FRAUD_DECIDED, groupId = "ledger-settlement-group")
    @Transactional
    public void onFraudDecision(String rawMessage) {
        FraudDecisionEvent event = objectMapper.readValue(rawMessage, FraudDecisionEvent.class);

        // 1. Idempotência (ADR-001): ignora entregas duplicadas do Kafka
        try {
            processedEventRepository.saveAndFlush(new ProcessedEvent(event.eventId(), Instant.now()));
        } catch (DataIntegrityViolationException ex) {
            log.warn("Duplicate FraudDecisionEvent ignored: eventId={}", event.eventId());
            return;
        }

        Transfer transfer = transferRepository.findById(event.transferId())
                .orElseThrow(() -> new IllegalStateException("Transfer not found: " + event.transferId()));

        // Guarda de máquina de estados: apenas transferências PENDING podem ser finalizadas
        if (!transfer.isPending()) {
            log.warn("Transfer {} is already in terminal state {}, ignoring decision",
                    transfer.getId(), transfer.getStatus());
            return;
        }

        // 2. Ordenação Canônica de Locks (ADR-002) antes de mutar saldos
        UUID sourceId = transfer.getSourceAccountId();
        UUID destId = transfer.getDestinationAccountId();
        UUID firstLockId = sourceId.compareTo(destId) < 0 ? sourceId : destId;
        UUID secondLockId = sourceId.compareTo(destId) < 0 ? destId : sourceId;

        Account firstLocked = accountRepository.findByIdForUpdate(firstLockId).orElseThrow();
        Account secondLocked = accountRepository.findByIdForUpdate(secondLockId).orElseThrow();

        Account sourceAccount = firstLocked.getId().equals(sourceId) ? firstLocked : secondLocked;
        Account destAccount = firstLocked.getId().equals(destId) ? firstLocked : secondLocked;

        if ("APPROVED".equalsIgnoreCase(event.decision())) {
            sourceAccount.confirmDebit(transfer.getAmount());
            destAccount.creditSettled(transfer.getAmount());
            transfer.markSettled();
            log.info("Transfer SETTLED: transferId={}, amount={}", transfer.getId(), transfer.getAmount());
        } else {
            sourceAccount.releaseHold(transfer.getAmount());
            transfer.markRejected(event.reason());

            // Lançamentos compensatórios imutáveis (ADR-002)
            Instant now = Instant.now();
            LedgerEntry reversalCredit = LedgerEntry.builder()
                    .id(UUID.randomUUID())
                    .transferId(transfer.getId())
                    .accountId(sourceId)
                    .entryType(EntryType.CREDIT)
                    .amount(transfer.getAmount())
                    .createdAt(now)
                    .build();

            LedgerEntry reversalDebit = LedgerEntry.builder()
                    .id(UUID.randomUUID())
                    .transferId(transfer.getId())
                    .accountId(destId)
                    .entryType(EntryType.DEBIT)
                    .amount(transfer.getAmount().negate())
                    .createdAt(now)
                    .build();

            ledgerEntryRepository.saveAll(List.of(reversalCredit, reversalDebit));
            log.warn("Transfer REJECTED & compensated: transferId={}, reason={}", transfer.getId(), event.reason());
        }
    }
}