package com.northrail.ledger.application.service;

import com.northrail.ledger.config.KafkaAndSchedulingConfig;
import com.northrail.ledger.domain.model.OutboxEvent;
import com.northrail.ledger.domain.repository.OutboxEventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.concurrent.TimeUnit;

@Component
@RequiredArgsConstructor
@Slf4j
public class OutboxRelayScheduler {

    private final OutboxEventRepository outboxEventRepository;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;

    @Scheduled(fixedDelay = 250)
    @Transactional
    public void publishPendingEvents() {
        List<OutboxEvent> batch = outboxEventRepository.findBatchForProcessing();
        if (batch.isEmpty()) {
            return;
        }

        for (OutboxEvent event : batch) {
            try {
                // Extrai sourceAccountId do JSON para garantir ordenação por conta no Kafka
                JsonNode root = objectMapper.readTree(event.getPayload());
                String partitionKey = root.get("sourceAccountId").asText();

                kafkaTemplate.send(
                        KafkaAndSchedulingConfig.TOPIC_TRANSFERS_INITIATED,
                        partitionKey,
                        event.getPayload()
                ).get(5, TimeUnit.SECONDS); // Aguarda ACK síncrono do broker antes de marcar como enviado

                event.markAsProcessed();
                log.info("Published outbox eventId={} to Kafka with partitionKey={}", event.getId(), partitionKey);
            } catch (Exception ex) {
                log.error("Failed to publish outbox eventId={}, will retry on next poll", event.getId(), ex);
                break; // Interrompe o lote para preservar a ordem cronológica da fila
            }
        }
    }
}