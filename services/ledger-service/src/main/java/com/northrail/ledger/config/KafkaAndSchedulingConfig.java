package com.northrail.ledger.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.util.backoff.ExponentialBackOff;

@Configuration
@EnableScheduling
public class KafkaAndSchedulingConfig {

    public static final String TOPIC_TRANSFERS_INITIATED = "northrail.transfers.initiated";
    public static final String TOPIC_FRAUD_DECIDED = "northrail.fraud.decided";

    @Bean
    public NewTopic transfersInitiatedTopic() {
        return TopicBuilder.name(TOPIC_TRANSFERS_INITIATED)
                .partitions(3)
                .replicas(1)
                .build();
    }

    @Bean
    public NewTopic fraudDecidedTopic() {
        return TopicBuilder.name(TOPIC_FRAUD_DECIDED)
                .partitions(3)
                .replicas(1)
                .build();
    }

    @Bean
    public DefaultErrorHandler errorHandler(KafkaTemplate<String, String> kafkaTemplate) {
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(
                kafkaTemplate,
                (record, ex) -> new TopicPartition(record.topic() + ".dlq", 0)
        );
        ExponentialBackOff backOff = new ExponentialBackOff(1000L, 2.0);
        backOff.setMaxElapsedTime(7000L);
        return new DefaultErrorHandler(recoverer, backOff);
    }
}