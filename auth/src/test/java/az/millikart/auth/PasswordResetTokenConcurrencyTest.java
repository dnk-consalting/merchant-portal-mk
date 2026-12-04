package az.millikart.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import az.millikart.auth.domain.PasswordResetToken;
import az.millikart.auth.domain.User;
import az.millikart.auth.repository.PasswordResetTokenRepository;
import az.millikart.auth.repository.UserRepository;
import az.millikart.common.testing.PostgresIntegrationTest;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

// Из двух одновременных сбросов по одной ссылке пароль меняет один. Нужна PostgreSQL: у H2 свои блокировки.
@PostgresIntegrationTest
class PasswordResetTokenConcurrencyTest {

    // Чтобы второй поток точно успел встать в ожидание.
    private static final long HOLD_MILLIS = 300;

    @Autowired
    private PasswordResetTokenRepository tokens;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private ExecutorService pool;
    private UUID tokenId;
    private UUID userId;

    @BeforeEach
    void setUp() {
        userId = userRepository.save(User.builder()
                .username("reset-race-" + UUID.randomUUID() + "@comp01.com")
                .passwordHash("not-a-real-hash")
                .fullName("Reset Race")
                .role("COMPANY_EMPLOYEE")
                .status("ACTIVE")
                .build()).getId();
        Instant now = Instant.now();
        tokenId = tokens.save(PasswordResetToken.builder()
                .userId(userId)
                .tokenHash(UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", ""))
                .createdAt(now)
                .expiresAt(now.plus(Duration.ofMinutes(30)))
                .build()).getId();
        pool = Executors.newFixedThreadPool(2);
    }

    @AfterEach
    void tearDown() {
        pool.shutdownNow();
        userRepository.deleteById(userId);
    }

    @Test
    void twoConcurrentUses_ofOneLink_succeedExactlyOnce() throws Exception {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        CountDownLatch firstUpdated = new CountDownLatch(1);

        Future<Integer> first = pool.submit(() -> tx.execute(status -> {
            int updated = tokens.markUsedIfLive(tokenId, Instant.now());
            firstUpdated.countDown();
            sleep();
            return updated;
        }));
        assertTrue(firstUpdated.await(5, TimeUnit.SECONDS), "the first use did not reach its update in time");
        Future<Integer> second = pool.submit(() -> tx.execute(status -> tokens.markUsedIfLive(tokenId, Instant.now())));

        assertEquals(1, first.get(5, TimeUnit.SECONDS));
        assertEquals(0, second.get(5, TimeUnit.SECONDS), "the second use must find the link spent");
    }

    private static void sleep() {
        try {
            Thread.sleep(HOLD_MILLIS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
