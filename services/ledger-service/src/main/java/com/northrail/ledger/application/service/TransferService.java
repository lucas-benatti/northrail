package com.northrail.ledger.application.service;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import com.northrail.ledger.application.dto.CreateTransferRequest;
import com.northrail.ledger.application.dto.TransferInitiatedPayload;
import com.northrail.ledger.application.dto.TransferResponse;
import com.northrail.ledger.domain.model.*;
import com.northrail.ledger.domain.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class TransferService {

        private final AccountRepository accountRepository;
        private final TransferRepository transferRepository;
        private final LedgerEntryRepository ledgerEntryRepository;
        private final OutboxEventRepository outboxEventRepository;
        private final ObjectMapper objectMapper;

        @Transactional
        public TransferResponse initiateTransfer(String idempotencyKey, String callerSubject,
                        CreateTransferRequest request) {
                if (request.sourceAccountId().equals(request.destinationAccountId())) {
                        throw new IllegalArgumentException("Source and destination accounts must be distinct");
                }

                // 1. Verificação de Idempotência
                Optional<Transfer> existing = transferRepository.findByIdempotencyKey(idempotencyKey);
                if (existing.isPresent()) {
                        log.info("Idempotent replay detected for key={}, returning existing transfer={}",
                                        idempotencyKey, existing.get().getId());
                        return TransferResponse.from(existing.get());
                }

                // 2. Ordenação Canônica de Locks (ADR-002) para impedir Deadlocks
                UUID sourceId = request.sourceAccountId();
                UUID destId = request.destinationAccountId();
                UUID firstLockId = sourceId.compareTo(destId) < 0 ? sourceId : destId;
                UUID secondLockId = sourceId.compareTo(destId) < 0 ? destId : sourceId;

                Account firstLocked = accountRepository.findByIdForUpdate(firstLockId)
                                .orElseThrow(() -> new IllegalArgumentException("Account not found: " + firstLockId));
                Account secondLocked = accountRepository.findByIdForUpdate(secondLockId)
                                .orElseThrow(() -> new IllegalArgumentException("Account not found: " + secondLockId));

                Account sourceAccount = firstLocked.getId().equals(sourceId) ? firstLocked : secondLocked;

                if (!sourceAccount.getOwnerSubject().equals(callerSubject)) {
                        throw new org.springframework.security.access.AccessDeniedException(
                                        "Caller is not authorized to debit source account: " + sourceId);
                }

                // 3. Reserva Contábil com precisão decimal (Banker's Rounding)
                var normalizedAmount = request.amount().setScale(4, RoundingMode.HALF_EVEN);
                sourceAccount.reserveFunds(normalizedAmount);

                Instant now = Instant.now();
                UUID transferId = UUID.randomUUID();

                Transfer transfer = Transfer.builder()
                                .id(transferId)
                                .idempotencyKey(idempotencyKey)
                                .sourceAccountId(sourceId)
                                .destinationAccountId(destId)
                                .amount(normalizedAmount)
                                .currency(request.currency().toUpperCase())
                                .status(TransferStatus.PENDING)
                                .createdAt(now)
                                .updatedAt(now)
                                .build();
                transferRepository.save(transfer);

                // 4. Lançamentos Imutáveis de Partidas Dobradas (soma = 0)
                LedgerEntry debitEntry = LedgerEntry.builder()
                                .id(UUID.randomUUID())
                                .transferId(transferId)
                                .accountId(sourceId)
                                .entryType(EntryType.DEBIT)
                                .amount(normalizedAmount.negate())
                                .createdAt(now)
                                .build();

                LedgerEntry creditEntry = LedgerEntry.builder()
                                .id(UUID.randomUUID())
                                .transferId(transferId)
                                .accountId(destId)
                                .entryType(EntryType.CREDIT)
                                .amount(normalizedAmount)
                                .createdAt(now)
                                .build();

                ledgerEntryRepository.saveAll(List.of(debitEntry, creditEntry));

                // 5. Gravação Atômica no Transactional Outbox (ADR-001)
                UUID eventId = UUID.randomUUID();
                TransferInitiatedPayload payload = new TransferInitiatedPayload(
                                eventId, transferId, sourceId, destId, normalizedAmount, transfer.getCurrency(), now);

                OutboxEvent outboxEvent = OutboxEvent.builder()
                                .id(eventId)
                                .aggregateType("TRANSFER")
                                .aggregateId(transferId)
                                .eventType("TransferInitiated")
                                .payload(serialize(payload))
                                .status("UNPROCESSED")
                                .createdAt(now)
                                .build();
                outboxEventRepository.save(outboxEvent);

                return TransferResponse.from(transfer);
        }

        @Transactional(readOnly = true)
        public Optional<TransferResponse> findExistingTransfer(String idempotencyKey) {
                return transferRepository.findByIdempotencyKey(idempotencyKey)
                                .map(TransferResponse::from);
        }

        private String serialize(Object payload) {
                try {
                        return objectMapper.writeValueAsString(payload);
                } catch (JacksonException e) {
                        throw new IllegalStateException("Failed to serialize outbox event payload", e);
                }
        }

        @Transactional(readOnly = true)
        public TransferResponse getTransfer(UUID transferId) {
                return transferRepository.findById(transferId)
                                .map(TransferResponse::from)
                                .orElseThrow(() -> new IllegalArgumentException("Transfer not found: " + transferId));
        }

        @Transactional(readOnly = true)
        public List<TransferResponse> listTransfersForUser(String callerSubject) {
                List<UUID> myAccountIds = accountRepository.findByOwnerSubject(callerSubject).stream()
                                .map(Account::getId)
                                .toList();
                if (myAccountIds.isEmpty()) {
                        return List.of();
                }
                return transferRepository.findByAccountIds(myAccountIds).stream()
                                .map(TransferResponse::from)
                                .toList();
        }
}