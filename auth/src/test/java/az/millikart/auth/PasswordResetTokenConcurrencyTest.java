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

// Р-144: два одновременных подтверждения одной ссылки — пароль меняет ровно одно. Держит это условный UPDATE
// markUsedIfLive: второй ждёт замок строки и после коммита первого находит её израсходованной. Лимитер входа
// второй запрос того же логина отбил бы раньше, но только в одном экземпляре — поэтому проверка на уровне базы
// и на настоящей PostgreSQL: блокировки и изоляция у H2 свои.
@PostgresIntegrationTest
class PasswordResetTokenConcurrencyTest {

    // Достаточно долго, чтобы второй поток заведомо стоял в блокировке, пока первый не закоммитил.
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
