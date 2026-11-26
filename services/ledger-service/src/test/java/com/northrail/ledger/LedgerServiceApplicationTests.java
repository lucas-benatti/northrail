package com.northrail.ledger;

import com.northrail.ledger.application.dto.CreateTransferRequest;
import com.northrail.ledger.application.dto.TransferResponse;
import com.northrail.ledger.domain.model.Account;
import com.northrail.ledger.domain.repository.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class LedgerServiceApplicationTests {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
            DockerImageName.parse("postgres:17-alpine")
    );

    @Container
    @ServiceConnection
    static KafkaContainer kafka = new KafkaContainer(
            DockerImageName.parse("apache/kafka-native:3.8.0")
    );

    @LocalServerPort
    private int port;

    @Autowired private AccountRepository accountRepository;
    @Autowired private TransferRepository transferRepository;
    @Autowired private LedgerEntryRepository ledgerEntryRepository;
    @Autowired private OutboxEventRepository outboxEventRepository;

    @Test
    void shouldHandleConcurrentDuplicateTransfersIdempotently() throws Exception {
        UUID sourceId = UUID.randomUUID();
        UUID destId = UUID.randomUUID();
        Instant now = Instant.now();

        accountRepository.saveAll(List.of(
                Account.builder()
                        .id(sourceId).accountNumber("CA-1001").ownerName("Alice Martin")
                        .currency("CAD").ledgerBalance(new BigDecimal("1000.0000"))
                        .availableBalance(new BigDecimal("1000.0000")).status("ACTIVE")
                        .createdAt(now).updatedAt(now).build(),
                Account.builder()
                        .id(destId).accountNumber("CA-2002").ownerName("Bob Tremblay")
                        .currency("CAD").ledgerBalance(new BigDecimal("500.0000"))
                        .availableBalance(new BigDecimal("500.0000")).status("ACTIVE")
                        .createdAt(now).updatedAt(now).build()
        ));

        String idempotencyKey = "idem-" + UUID.randomUUID();
        CreateTransferRequest request = new CreateTransferRequest(
                sourceId, destId, new BigDecimal("250.00"), "CAD"
        );

        RestClient client = RestClient.create("http://localhost:" + port);
        int threads = 5;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch readyLatch = new CountDownLatch(threads);
        CountDownLatch startLatch = new CountDownLatch(1);

        List<Future<ResponseEntity<TransferResponse>>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(executor.submit(() -> {
                readyLatch.countDown();
                startLatch.await(); // Libera as 5 requisições no exato mesmo instante
                return client.post()
                        .uri("/v1/transfers")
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

        // Todas as 5 threads receberam o MESMO transferId
        assertThat(returnedTransferIds).hasSize(5);
        assertThat(returnedTransferIds.stream().distinct().count()).isEqualTo(1);

        // Saldo disponível caiu apenas 1x (1000 - 250 = 750), ledger_balance intacto (PENDING)
        Account updatedSource = accountRepository.findById(sourceId).orElseThrow();
        assertThat(updatedSource.getAvailableBalance()).isEqualByComparingTo("750.0000");
        assertThat(updatedSource.getLedgerBalance()).isEqualByComparingTo("1000.0000");

        // Apenas 1 transferência, 2 partidas dobradas e 1 evento no Outbox
        assertThat(transferRepository.count()).isEqualTo(1);
        assertThat(ledgerEntryRepository.count()).isEqualTo(2);
        assertThat(outboxEventRepository.count()).isEqualTo(1);
    }
}