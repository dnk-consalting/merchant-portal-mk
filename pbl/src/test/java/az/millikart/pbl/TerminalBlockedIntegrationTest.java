package az.millikart.pbl;

import az.millikart.common.security.CredentialCipher;
import org.springframework.jdbc.core.JdbcTemplate;
import az.millikart.common.testing.PostgresIntegrationTest;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import az.millikart.common.exception.InvalidStateException;
import az.millikart.common.security.JwtProvider;
import az.millikart.pbl.domain.PaymentLink;
import az.millikart.pbl.domain.PaymentLinkStatus;
import az.millikart.pbl.domain.PaymentType;
import az.millikart.pbl.domain.Terminal;
import az.millikart.pbl.domain.TerminalStatus;
import az.millikart.pbl.domain.Transaction;
import az.millikart.pbl.domain.TransactionStatus;
import az.millikart.pbl.domain.UsageType;
import az.millikart.txpg.AcquiringClient;
import az.millikart.txpg.dto.MoneyOperationResult;
import az.millikart.pbl.repository.PaymentLinkRepository;
import az.millikart.pbl.repository.TerminalRepository;
import az.millikart.pbl.repository.TransactionRepository;
import az.millikart.pbl.service.OpenLinkService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

// Блокировка терминала запрещает только новые платежи. Списание, возврат и проверка статуса должны работать.
@PostgresIntegrationTest
class TerminalBlockedIntegrationTest {

    private static final int BLOCKED_TERMINAL = 820001;
    private static final int ACTIVE_TERMINAL = 820002;
    private static final BigDecimal AMOUNT = new BigDecimal("100.00");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JwtProvider jwtProvider;

    @Autowired
    private OpenLinkService openLinkService;

    @Autowired
    private PaymentLinkRepository paymentLinkRepository;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private TerminalRepository terminalRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private CredentialCipher credentialCipher;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @MockBean
    private AcquiringClient acquiringClient;

    private String headToken;

    @BeforeEach
    void setUp() {
        transactionRepository.deleteAll();
        paymentLinkRepository.deleteAll();
        terminalRepository.deleteAll();
        CompanyCredentialsFixture.seed(jdbcTemplate, credentialCipher, "test-company");

        terminalRepository.save(terminal(BLOCKED_TERMINAL, TerminalStatus.BLOCKED));
        terminalRepository.save(terminal(ACTIVE_TERMINAL, TerminalStatus.ACTIVE));

        headToken = "Bearer " + jwtProvider.generateToken(
                "head-user", "head-user@test.com", "COMPANY_HEAD", "test-company");
    }

    @Test
    void openingSuspendedLink_isRefused_andNoOrderIsRegistered() {
        UUID linkId = link(BLOCKED_TERMINAL, PaymentLinkStatus.SUSPENDED).getId();

        assertThatThrownBy(() -> openLinkService.openAndBuildRedirect(linkId, "203.0.113.9", "curl"))
                .isInstanceOf(InvalidStateException.class)
                // Плательщику не сообщаем о терминале.
                .hasMessageNotContainingAny("terminal", "BLOCKED", String.valueOf(BLOCKED_TERMINAL));

        verify(acquiringClient, never()).createEcomOrder(any(), any(), any(), any(), anyString());
        assertThat(transactionRepository.count()).isZero();
    }

    // Терминал проверяется отдельно: после неполной блокировки ссылка могла остаться активной.
    @Test
    void openingActiveLinkOnBlockedTerminal_isRefused() {
        UUID linkId = link(BLOCKED_TERMINAL, PaymentLinkStatus.ACTIVE).getId();

        assertThatThrownBy(() -> openLinkService.openAndBuildRedirect(linkId, "203.0.113.9", "curl"))
                .isInstanceOf(InvalidStateException.class);

        verify(acquiringClient, never()).createEcomOrder(any(), any(), any(), any(), anyString());
    }

    // Занятая ссылка — сразу отказ. Терминал читается после замка, иначе открытие не заметит его блокировку.
    @Test
    void terminalBlockedWhileTheOpenWaitsForTheLock_stopsThePayment() throws Exception {
        terminalRepository.save(terminal(ACTIVE_TERMINAL, TerminalStatus.ACTIVE));
        UUID linkId = link(ACTIVE_TERMINAL, PaymentLinkStatus.ACTIVE).getId();

        CountDownLatch lockHeld = new CountDownLatch(1);
        CountDownLatch openRefused = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> holder = executor.submit(() -> new TransactionTemplate(transactionManager)
                    .execute(status -> {
                        paymentLinkRepository.findWithLockById(linkId);
                        lockHeld.countDown();
                        // Блокируем терминал только после отказа открытию: до этого он должен быть активен.
                        await(openRefused);
                        terminalRepository.save(terminal(ACTIVE_TERMINAL, TerminalStatus.BLOCKED));
                        return null;
                    }));

            assertThat(lockHeld.await(5, TimeUnit.SECONDS)).isTrue();

            assertThatThrownBy(() -> openLinkService.openAndBuildRedirect(linkId, "203.0.113.9", "curl"))
                    .as("while another transaction holds the link, the open is refused at once")
                    .isInstanceOf(PessimisticLockingFailureException.class);
            openRefused.countDown();

            holder.get(5, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }

        assertThatThrownBy(() -> openLinkService.openAndBuildRedirect(linkId, "203.0.113.9", "curl"))
                .as("the next open must see the block that landed under the lock")
                .isInstanceOf(InvalidStateException.class);

        verify(acquiringClient, never()).createEcomOrder(any(), any(), any(), any(), anyString());
        assertThat(transactionRepository.count())
                .as("no payment attempt may exist for a terminal blocked before the lock was granted")
                .isZero();
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("the open was not refused in time");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    @Test
    void creatingLinkOnBlockedTerminal_returns400() throws Exception {
        mockMvc.perform(post("/api/v1/payment-links")
                        .header(HttpHeaders.AUTHORIZATION, headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createLinkBody(BLOCKED_TERMINAL)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("blocked")));

        assertThat(paymentLinkRepository.count()).isZero();
    }

    @Test
    void creatingLinkOnActiveTerminal_stillWorks() throws Exception {
        mockMvc.perform(post("/api/v1/payment-links")
                        .header(HttpHeaders.AUTHORIZATION, headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createLinkBody(ACTIVE_TERMINAL)))
                .andExpect(status().isCreated());
    }

    // --- Мерчант не ставит и не снимает SUSPENDED ---

    @Test
    void merchantCannotSuspendALinkByHand() throws Exception {
        PaymentLink link = link(ACTIVE_TERMINAL, PaymentLinkStatus.ACTIVE);

        mockMvc.perform(patch("/api/v1/payment-links/" + link.getId())
                        .header(HttpHeaders.AUTHORIZATION, headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"SUSPENDED\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("blocking terminal")));

        assertThat(paymentLinkRepository.findById(link.getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentLinkStatus.ACTIVE);
    }

    @Test
    void merchantCannotReactivateASuspendedLink() throws Exception {
        PaymentLink link = link(BLOCKED_TERMINAL, PaymentLinkStatus.SUSPENDED);

        mockMvc.perform(patch("/api/v1/payment-links/" + link.getId())
                        .header(HttpHeaders.AUTHORIZATION, headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ACTIVE\"}"))
                .andExpect(status().isBadRequest())
                // В ответе должна быть причина: заблокирован терминал, а не ссылка.
                .andExpect(jsonPath("$.message", containsString("terminal")));

        assertThat(paymentLinkRepository.findById(link.getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentLinkStatus.SUSPENDED);
    }

    @Test
    void merchantCannotCancelASuspendedLinkEither() throws Exception {
        PaymentLink link = link(BLOCKED_TERMINAL, PaymentLinkStatus.SUSPENDED);

        mockMvc.perform(patch("/api/v1/payment-links/" + link.getId())
                        .header(HttpHeaders.AUTHORIZATION, headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"CANCELED\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void suspendedLinksRemainVisibleToTheMerchant() throws Exception {
        link(BLOCKED_TERMINAL, PaymentLinkStatus.SUSPENDED);

        mockMvc.perform(get("/api/v1/payment-links")
                        .param("status", "SUSPENDED")
                        .header(HttpHeaders.AUTHORIZATION, headToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(1)))
                .andExpect(jsonPath("$.content[0].status", is("SUSPENDED")));
    }

    // --- Что работает при блокировке ---

    // Блокировка терминала не должна мешать вернуть деньги.
    @Test
    void refundOnBlockedTerminal_goesThrough() throws Exception {
        Transaction paid = transaction(BLOCKED_TERMINAL, TransactionStatus.SUCCESS, PaymentType.SMS, null);
        when(acquiringClient.refund(any(), any(), any()))
                .thenReturn(new MoneyOperationResult("REF-1", "RRN-1", "APPR-1", Map.of("status", "ok")));

        mockMvc.perform(post("/api/v1/transactions/" + paid.getId() + "/refund")
                        .header(HttpHeaders.AUTHORIZATION, headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":100.00}"))
                .andExpect(status().isOk());

        assertThat(transactionRepository.findById(paid.getId()).orElseThrow().getStatus())
                .isEqualTo(TransactionStatus.REFUNDED);
    }

    // Холд, взятый до блокировки, должен списываться: иначе деньги останутся замороженными, снять его мы не можем.
    @Test
    void captureOnBlockedTerminal_goesThrough() throws Exception {
        Transaction held = transaction(BLOCKED_TERMINAL, TransactionStatus.AUTHORIZED, PaymentType.DMS, null);
        when(acquiringClient.completeDms(any(), any(), any()))
                .thenReturn(new MoneyOperationResult("CAP-1", "RRN-2", "APPR-2", Map.of("status", "ok")));

        mockMvc.perform(post("/api/v1/transactions/" + held.getId() + "/complete")
                        .header(HttpHeaders.AUTHORIZATION, headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":100.00}"))
                .andExpect(status().isOk());

        assertThat(transactionRepository.findById(held.getId()).orElseThrow().getStatus())
                .isEqualTo(TransactionStatus.SUCCESS);
    }

    // Начатый до блокировки платёж должен получить итог, иначе он навсегда останется PENDING.
    @Test
    void statusPollOnBlockedTerminal_reachesAFinalStatus() throws Exception {
        Transaction pending = transaction(BLOCKED_TERMINAL, TransactionStatus.PENDING, PaymentType.SMS, "ORD-POLL");
        when(acquiringClient.getOrderStatus(anyString(), anyString(), any()))
                .thenReturn(Map.of("status", "FullyPaid"));

        mockMvc.perform(get("/api/v1/transactions/" + pending.getId() + "/status")
                        .header(HttpHeaders.AUTHORIZATION, headToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("SUCCESS")));

        assertThat(transactionRepository.findById(pending.getId()).orElseThrow().getStatus())
                .isEqualTo(TransactionStatus.SUCCESS);
    }

    private static Terminal terminal(int id, TerminalStatus status) {
        return Terminal.builder()
                .id(id)
                .name("Terminal " + id)
                .login("TerminalSys/Admin").terminalRid("TID-Admin")
                .companyId("test-company")
                .status(status)
                .build();
    }

    private PaymentLink link(int terminalId, PaymentLinkStatus status) {
        String key = UUID.randomUUID().toString().substring(0, 8);
        return paymentLinkRepository.save(PaymentLink.builder()
                .providerReference("RID-" + key)
                .merchantOrderId("order-" + key)
                .terminalId(terminalId)
                .amount(AMOUNT)
                .currency("AZN")
                .description("Fixture " + key)
                .paymentType(PaymentType.SMS)
                .usageType(UsageType.SINGLE)
                .currentPaymentsCount(0)
                .status(status)
                .expiresAt(Instant.now().plus(1, ChronoUnit.DAYS))
                .build());
    }

    private Transaction transaction(int terminalId, TransactionStatus status,
                                    PaymentType paymentType, String providerOrderId) {
        String key = UUID.randomUUID().toString().substring(0, 8);
        PaymentLink link = paymentLinkRepository.save(PaymentLink.builder()
                .providerReference("RID-" + key)
                .merchantOrderId("order-" + key)
                .terminalId(terminalId)
                .amount(AMOUNT)
                .currency("AZN")
                .description("Fixture " + key)
                .paymentType(paymentType)
                .usageType(UsageType.SINGLE)
                .currentPaymentsCount(0)
                .status(PaymentLinkStatus.SUSPENDED)
                .build());

        return transactionRepository.save(Transaction.builder()
                .link(link)
                .ridByMerchant(UUID.randomUUID())
                .providerOrderId(providerOrderId != null ? providerOrderId : "ORD-" + key)
                .providerPassword("provider-password")
                .amount(AMOUNT)
                .capturedAmount(null)
                .refundedAmount(BigDecimal.ZERO)
                .status(status)
                .build());
    }

    private String createLinkBody(int terminalId) throws Exception {
        return objectMapper.writeValueAsString(Map.of(
                "merchantOrderId", "order-" + UUID.randomUUID().toString().substring(0, 8),
                "terminal", terminalId,
                "amount", AMOUNT,
                "currency", "AZN",
                "description", "New link",
                "paymentType", "SMS",
                "usageType", "SINGLE"));
    }
}
