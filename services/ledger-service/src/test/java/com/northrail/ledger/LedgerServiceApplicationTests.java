package com.northrail.ledger;

import com.northrail.ledger.application.dto.CreateTransferRequest;
import com.northrail.ledger.application.dto.TransferResponse;
import com.northrail.ledger.domain.model.Account;
import com.northrail.ledger.domain.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class LedgerServiceApplicationTests {

        @Container
        @ServiceConnection
        static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
                        DockerImageName.parse("postgres:17-alpine"));

        @Container
        @ServiceConnection
        static KafkaContainer kafka = new KafkaContainer(
                        DockerImageName.parse("apache/kafka-native:3.8.0"));

        @Container
        @ServiceConnection(name = "redis")
        static GenericContainer<?> redis = new GenericContainer<>(
                        DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379);

        @TestConfiguration
        static class TestJwtConfig {
                @Bean
                @Primary
                JwtDecoder testJwtDecoder() {
                        // O valor do token Bearer nos testes representa diretamente o 'sub' do usuário
                        return token -> Jwt.withTokenValue(token)
                                        .header("alg", "none")
                                        .subject(token)
                                        .claim("realm_access", Map.of("roles", List.of("ROLE_CUSTOMER", "ROLE_ADMIN")))
                                        .issuedAt(Instant.now())
                                        .expiresAt(Instant.now().plusSeconds(3600))
                                        .build();
                }
        }

        @LocalServerPort
        private int port;

        @Autowired
        private AccountRepository accountRepository;
        @Autowired
        private TransferRepository transferRepository;
        @Autowired
        private LedgerEntryRepository ledgerEntryRepository;
        @Autowired
        private OutboxEventRepository outboxEventRepository;

        @BeforeEach
        void cleanDb() {
                outboxEventRepository.deleteAll();
                ledgerEntryRepository.deleteAll();
                transferRepository.deleteAll();
                accountRepository.deleteAll();
        }

        @Test
        void shouldHandleConcurrentDuplicateTransfersIdempotently() throws Exception {
                UUID sourceId = UUID.randomUUID();
                UUID destId = UUID.randomUUID();
                Instant now = Instant.now();

                accountRepository.saveAll(List.of(
                                Account.builder()
                                                .id(sourceId).accountNumber("CA-1001").ownerName("Alice Martin")
                                                .ownerSubject("alice-sub-123").currency("CAD")
                                                .ledgerBalance(new BigDecimal("1000.0000"))
                                                .availableBalance(new BigDecimal("1000.0000")).status("ACTIVE")
                                                .createdAt(now).updatedAt(now).build(),
                                Account.builder()
                                                .id(destId).accountNumber("CA-2002").ownerName("Bob Tremblay")
                                                .ownerSubject("bob-sub-456").currency("CAD")
                                                .ledgerBalance(new BigDecimal("500.0000"))
                                                .availableBalance(new BigDecimal("500.0000")).status("ACTIVE")
                                                .createdAt(now).updatedAt(now).build()));

                String idempotencyKey = "idem-" + UUID.randomUUID();
                CreateTransferRequest request = new CreateTransferRequest(
                                sourceId, destId, new BigDecimal("250.00"), "CAD");

                RestClient client = RestClient.create("http://localhost:" + port);
                int threads = 5;
                ExecutorService executor = Executors.newFixedThreadPool(threads);
                CountDownLatch readyLatch = new CountDownLatch(threads);
                CountDownLatch startLatch = new CountDownLatch(1);

                List<Future<ResponseEntity<TransferResponse>>> futures = new ArrayList<>();
                for (int i = 0; i < threads; i++) {
                        futures.add(executor.submit(() -> {
                                readyLatch.countDown();
                                startLatch.await();
                                return client.post()
                                                .uri("/v1/transfers")
                                                .header("Authorization", "Bearer alice-sub-123")
                                                .header("Idempotency-Key", idempotencyKey)
                                                .body(request)
                                                .retrieve()
                                                .toEntity(TransferResponse.class);
                        }));
                }

                readyLatch.await();
                startLatch.countDown();

                List<UUID> returnedTransferIds = new ArrayList<>();
                for (Future<ResponseEntity<TransferResponse>> future : futures) {
                        ResponseEntity<TransferResponse> response = future.get(10, TimeUnit.SECONDS);
                        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
                        returnedTransferIds.add(response.getBody().transferId());
                }
                executor.shutdown();

                assertThat(returnedTransferIds.stream().distinct().count()).isEqualTo(1);
                assertThat(accountRepository.findById(sourceId).orElseThrow().getAvailableBalance())
                                .isEqualByComparingTo("750.0000");
                assertThat(transferRepository.count()).isEqualTo(1);
                assertThat(ledgerEntryRepository.count()).isEqualTo(2);
        }

        @Test
        void shouldRejectBolaAttackWith403Forbidden() {
                UUID aliceAccountId = UUID.randomUUID();
                UUID bobAccountId = UUID.randomUUID();
                Instant now = Instant.now();

                accountRepository.saveAll(List.of(
                                Account.builder()
                                                .id(aliceAccountId).accountNumber("CA-3001").ownerName("Alice Martin")
                                                .ownerSubject("alice-sub-123").currency("CAD")
                                                .ledgerBalance(new BigDecimal("1000.0000"))
                                                .availableBalance(new BigDecimal("1000.0000")).status("ACTIVE")
                                                .createdAt(now).updatedAt(now).build(),
                                Account.builder()
                                                .id(bobAccountId).accountNumber("CA-4002").ownerName("Bob Tremblay")
                                                .ownerSubject("bob-sub-456").currency("CAD")
                                                .ledgerBalance(new BigDecimal("500.0000"))
                                                .availableBalance(new BigDecimal("500.0000")).status("ACTIVE")
                                                .createdAt(now).updatedAt(now).build()));

                RestClient client = RestClient.create("http://localhost:" + port);
                CreateTransferRequest maliciousRequest = new CreateTransferRequest(
                                aliceAccountId, bobAccountId, new BigDecimal("100.00"), "CAD");

                // Bob tenta transferir dinheiro DA conta da Alice usando o próprio token JWT
                assertThatThrownBy(() -> client.post()
                                .uri("/v1/transfers")
                                .header("Authorization", "Bearer bob-sub-456")
                                .header("Idempotency-Key", "attack-" + UUID.randomUUID())
                                .body(maliciousRequest)
                                .retrieve()
                                .toBodilessEntity())
                                .isInstanceOf(HttpClientErrorException.Forbidden.class);
        }
}