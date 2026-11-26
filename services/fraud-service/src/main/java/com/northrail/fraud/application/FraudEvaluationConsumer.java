package com.northrail.fraud.application;

import com.northrail.fraud.domain.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@Component
@RequiredArgsConstructor
@Slf4j
public class FraudEvaluationConsumer {

    private static final BigDecimal SINGLE_TX_LIMIT = new BigDecimal("10000.00");
    private static final BigDecimal VELOCITY_10MIN_LIMIT = new BigDecimal("9500.00");

    private final ProcessedEventRepository processedEventRepository;
    private final TransferEvaluationRepository evaluationRepository;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;

    public record TransferInitiatedEvent(
            UUID eventId,
            UUID transferId,
            UUID sourceAccountId,
            UUID destinationAccountId,
            BigDecimal amount,
            String currency,
            Instant occurredAt
    ) {}

    public record FraudDecisionEvent(
            UUID eventId,
            UUID transferId,
            UUID sourceAccountId,
            String decision,
            String reason,
            Instant decidedAt
    ) {}

    @KafkaListener(topics = "northrail.transfers.initiated", groupId = "fraud-evaluation-group")
    @Transactional
    public void onTransferInitiated(String rawMessage) {
        TransferInitiatedEvent event = objectMapper.readValue(rawMessage, TransferInitiatedEvent.class);

        // 1. Idempotent Consumer (ADR-001): trava duplicatas pelo eventId
        try {
            processedEventRepository.saveAndFlush(new ProcessedEvent(event.eventId(), Instant.now()));
        } catch (DataIntegrityViolationException ex) {
            log.warn("Duplicate TransferInitiated event ignored: eventId={}", event.eventId());
            return;
        }

        // 2. Regras de Risco / AML (FINTRAC Canadá)
        String decision = "APPROVED";
        String reason = "CLEARED";

        if (event.amount().compareTo(SINGLE_TX_LIMIT) >= 0) {
            decision = "REJECTED";
            reason = "FINTRAC_SINGLE_TRANSACTION_LIMIT_EXCEEDED";
        } else {
            Instant tenMinutesAgo = Instant.now().minus(10, ChronoUnit.MINUTES);
            BigDecimal recentVolume = evaluationRepository.sumApprovedAmountSince(
                    event.sourceAccountId(), tenMinutesAgo
            );
            if (recentVolume.add(event.amount()).compareTo(VELOCITY_10MIN_LIMIT) > 0) {
                decision = "REJECTED";
                reason = "AML_SMURFING_VELOCITY_DETECTED";
            }
        }

        Instant now = Instant.now();
        evaluationRepository.save(TransferEvaluation.builder()
                .id(UUID.randomUUID())
                .transferId(event.transferId())
                .sourceAccountId(event.sourceAccountId())
                .amount(event.amount())
                .decision(decision)
                .reason(reason)
                .evaluatedAt(now)
                .build());

        FraudDecisionEvent decisionEvent = new FraudDecisionEvent(
                UUID.randomUUID(), event.transferId(), event.sourceAccountId(), decision, reason, now
        );

        kafkaTemplate.send(
                "northrail.fraud.decided",
                event.sourceAccountId().toString(),
                objectMapper.writeValueAsString(decisionEvent)
        );

        log.info("Evaluated transferId={} -> decision={} ({})", event.transferId(), decision, reason);
    }
}