package az.millikart.pbl;

import static org.assertj.core.api.Assertions.assertThat;

import az.millikart.common.security.CredentialCipher;
import az.millikart.common.security.UserPrincipal;
import az.millikart.common.testing.PostgresIntegrationTest;
import az.millikart.pbl.domain.PaymentType;
import az.millikart.pbl.domain.Terminal;
import az.millikart.pbl.domain.UsageType;
import az.millikart.pbl.dto.CreatePaymentLinkRequest;
import az.millikart.pbl.repository.PaymentLinkRepository;
import az.millikart.pbl.repository.TerminalRepository;
import az.millikart.pbl.repository.TransactionRepository;
import az.millikart.pbl.service.ExternalLinkService;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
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
import org.springframework.jdbc.core.JdbcTemplate;

// Одновременные запросы с одним ключом идемпотентности не должны дать две ссылки: вторую останавливает уникальный
// индекс. В H2 блокировки другие, нужна PostgreSQL.
@PostgresIntegrationTest
class ExternalLinkIdempotencyConcurrencyTest {

    private static final int TERMINAL_ID = 123456789;
    private static final UUID CLIENT = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000001");
    private static final String CLIENT_ID = "mpc_aaaaaaaaaaaaaaaa";
    private static final int THREADS = 8;

    @Autowired private ExternalLinkService externalLinks;
    @Autowired private PaymentLinkRepository paymentLinkRepository;
    @Autowired private TransactionRepository transactionRepository;
    @Autowired private TerminalRepository terminalRepository;
    @Autowired private CredentialCipher credentialCipher;
    @Autowired private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        transactionRepository.deleteAll();
        paymentLinkRepository.deleteAll();
        terminalRepository.deleteAll();
        ApiClientFixture.clean(jdbcTemplate);
        CompanyCredentialsFixture.seed(jdbcTemplate, credentialCipher, "test-company");
        terminalRepository.save(Terminal.builder()
                .id(TERMINAL_ID)
                .name("Test Terminal")
                .login("TerminalSys/Admin").terminalRid("TID-Admin")
                .companyId("test-company")
                .build());
        ApiClientFixture.active(jdbcTemplate, CLIENT, CLIENT_ID, "test-company", false, TERMINAL_ID);
    }

    // База общая для классов на контейнере: строки за собой убираем.
    @AfterEach
    void tearDown() {
        paymentLinkRepository.deleteAll();
        ApiClientFixture.clean(jdbcTemplate);
    }

    @Test
    void concurrentCreations_withOneKey_makeExactlyOneLink_andEveryCallerGetsIt() throws Exception {
        UserPrincipal client = new UserPrincipal(CLIENT.toString(), CLIENT_ID, "API_CLIENT", "test-company");
        CreatePaymentLinkRequest request = new CreatePaymentLinkRequest("ORDER-1", TERMINAL_ID,
                new BigDecimal("100.50"), "AZN", null, null, PaymentType.SMS, UsageType.SINGLE, null, null, null);

        CountDownLatch startingGun = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        List<ExternalLinkService.Created> answers = new ArrayList<>();
        try {
            List<Future<ExternalLinkService.Created>> futures = new ArrayList<>();
            for (int i = 0; i < THREADS; i++) {
                futures.add(pool.submit(() -> {
                    startingGun.await();
                    return externalLinks.create("one-key", request, client);
                }));
            }
            startingGun.countDown();
            for (Future<ExternalLinkService.Created> future : futures) {
                answers.add(future.get(30, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(paymentLinkRepository.count()).as("one key — one link").isEqualTo(1);
        assertThat(answers).extracting(answer -> answer.link().id()).containsOnly(answers.getFirst().link().id());
        assertThat(answers.stream().filter(answer -> !answer.replayed()).count())
                .as("exactly one caller created the link, the rest were answered with it").isEqualTo(1);
    }
}
