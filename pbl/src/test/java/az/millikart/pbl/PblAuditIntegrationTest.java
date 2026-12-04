package az.millikart.pbl;

import az.millikart.common.security.CredentialCipher;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import az.millikart.common.audit.AuditLog;
import az.millikart.common.audit.AuditOutcome;
import az.millikart.common.exception.PaymentOutcomeUnknownException;
import az.millikart.common.security.JwtProvider;
import az.millikart.pbl.domain.PaymentLink;
import az.millikart.pbl.domain.PaymentLinkStatus;
import az.millikart.pbl.domain.PaymentType;
import az.millikart.pbl.domain.Terminal;
import az.millikart.pbl.domain.Transaction;
import az.millikart.pbl.domain.TransactionStatus;
import az.millikart.pbl.domain.UsageType;
import az.millikart.txpg.AcquiringClient;
import az.millikart.txpg.dto.MoneyOperationResult;
import az.millikart.pbl.repository.PaymentLinkRepository;
import az.millikart.pbl.repository.TerminalRepository;
import az.millikart.pbl.repository.TransactionRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

// Каждая операция с деньгами должна оставить след в журнале, особенно если эквайер её не подтвердил.
@SpringBootTest
@AutoConfigureMockMvc
class PblAuditIntegrationTest {

    private static final int TERMINAL_ID = 830001;
    private static final int FOREIGN_TERMINAL_ID = 830002;
    private static final BigDecimal AMOUNT = new BigDecimal("100.00");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JwtProvider jwtProvider;

    @Autowired
    private PaymentLinkRepository paymentLinkRepository;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private TerminalRepository terminalRepository;

    @Autowired
    private CredentialCipher credentialCipher;

    @Autowired
    private AuditLogTestRepository auditLogs;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockBean
    private AcquiringClient acquiringClient;

    private String headToken;

    @BeforeEach
    void setUp() {
        auditLogs.deleteAll();
        transactionRepository.deleteAll();
        paymentLinkRepository.deleteAll();
        terminalRepository.deleteAll();
        CompanyCredentialsFixture.seed(jdbcTemplate, credentialCipher, "test-company", "other-company");

        terminalRepository.save(terminal(TERMINAL_ID, "test-company"));
        terminalRepository.save(terminal(FOREIGN_TERMINAL_ID, "other-company"));

        headToken = "Bearer " + jwtProvider.generateToken(
                "head-user", "head-user@test.com", "COMPANY_HEAD", "test-company");
    }

    // --- Проведённые операции ---

    @Test
    void refund_isRecordedWithAmountAndAcquirerIdentifiers() throws Exception {
        Transaction paid = transaction(TransactionStatus.SUCCESS, PaymentType.SMS);
        when(acquiringClient.refund(any(), any(), any()))
                .thenReturn(new MoneyOperationResult("TRAN-77", "RID-42", "APPR-9", Map.of("status", "ok")));

        mockMvc.perform(post("/api/v1/transactions/" + paid.getId() + "/refund")
                        .header(HttpHeaders.AUTHORIZATION, headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":40.00}"))
                .andExpect(status().isOk());

        AuditLog record = single("REFUND");
        assertThat(record.getOutcome()).isEqualTo(AuditOutcome.SUCCESS);
        assertThat(record.getEntityType()).isEqualTo("TRANSACTION");
        assertThat(record.getEntityId()).isEqualTo(paid.getId().toString());
        assertThat(record.getPerformedBy()).isEqualTo("head-user@test.com");
        assertThat(record.getDetails())
                .contains("40.00", "AZN", "RID-42", "TRAN-77", "PARTIALLY_REFUNDED");
    }

    // Причину возврата больше негде посмотреть при споре, поэтому она есть в журнале.
    @Test
    void refund_recordsTheReasonTheMerchantGave() throws Exception {
        Transaction paid = transaction(TransactionStatus.SUCCESS, PaymentType.SMS);
        when(acquiringClient.refund(any(), any(), any()))
                .thenReturn(new MoneyOperationResult("TRAN-79", "RID-45", "APPR-8", Map.of("status", "ok")));

        mockMvc.perform(post("/api/v1/transactions/" + paid.getId() + "/refund")
                        .header(HttpHeaders.AUTHORIZATION, headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":40.00,\"reason\":\"  Goods returned by the customer  \"}"))
                .andExpect(status().isOk());

        assertThat(single("REFUND").getDetails()).endsWith("; reason: Goods returned by the customer");

        mockMvc.perform(post("/api/v1/transactions/" + paid.getId() + "/refund")
                        .header(HttpHeaders.AUTHORIZATION, headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":10.00,\"reason\":\"" + "x".repeat(256) + "\"}"))
                .andExpect(status().isBadRequest());
        verify(acquiringClient, times(1)).refund(any(), any(), any());
    }

    // Запись относится к компании терминала: иначе она не увидит возврат, сделанный администратором.
    @Test
    void anAdminRefund_isRecordedForTheCompanyOfTheTerminal() throws Exception {
        Transaction paid = transaction(TransactionStatus.SUCCESS, PaymentType.SMS);
        when(acquiringClient.refund(any(), any(), any()))
                .thenReturn(new MoneyOperationResult("TRAN-78", "RID-44", "APPR-7", Map.of("status", "ok")));
        String adminToken = "Bearer " + jwtProvider.generateToken("admin-user", "admin@millikart.az", "SYSTEM_ADMIN", null);

        mockMvc.perform(post("/api/v1/transactions/" + paid.getId() + "/refund")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":10.00}"))
                .andExpect(status().isOk());

        AuditLog record = single("REFUND");
        assertThat(record.getPerformedBy()).isEqualTo("admin@millikart.az");
        assertThat(record.getCompanyId()).isEqualTo("test-company");
    }

    @Test
    void capture_isRecordedWithAmountAndAcquirerIdentifiers() throws Exception {
        Transaction held = transaction(TransactionStatus.AUTHORIZED, PaymentType.DMS);
        when(acquiringClient.completeDms(any(), any(), any()))
                .thenReturn(new MoneyOperationResult("TRAN-88", "RID-43", "APPR-8", Map.of("status", "ok")));

        mockMvc.perform(post("/api/v1/transactions/" + held.getId() + "/complete")
                        .header(HttpHeaders.AUTHORIZATION, headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":100.00}"))
                .andExpect(status().isOk());

        AuditLog record = single("CAPTURE");
        assertThat(record.getDetails()).contains("100.00", "AZN", "RID-43", "TRAN-88");
    }

    // --- Неизвестный исход ---

    // Операция откатывается, но запись в журнале должна остаться: другого следа в базе нет.
    @Test
    void refundWithUnknownOutcome_isRecordedEvenThoughTheTransactionRolledBack() throws Exception {
        Transaction paid = transaction(TransactionStatus.SUCCESS, PaymentType.SMS);
        when(acquiringClient.refund(any(), any(), any()))
                .thenThrow(new PaymentOutcomeUnknownException("No confirmation received from the acquirer"));

        mockMvc.perform(post("/api/v1/transactions/" + paid.getId() + "/refund")
                        .header(HttpHeaders.AUTHORIZATION, headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":40.00,\"reason\":\"Duplicate charge\"}"))
                .andExpect(status().isBadGateway());

        Transaction unchanged = transactionRepository.findById(paid.getId()).orElseThrow();
        assertThat(unchanged.getStatus()).isEqualTo(TransactionStatus.SUCCESS);
        assertThat(unchanged.getRefundedAmount()).isEqualByComparingTo(BigDecimal.ZERO);

        // UNRESOLVED, а не SUCCESS: эту операцию человеку ещё предстоит проверить.
        AuditLog record = single("REFUND");
        assertThat(record.getOutcome()).isEqualTo(AuditOutcome.UNRESOLVED);
        assertThat(record.getDetails())
                .contains("40.00", "unconfirmed", "reconcile")
                .contains(paid.getProviderOrderId())
                .endsWith("; reason: Duplicate charge");
    }

    @Test
    void captureWithUnknownOutcome_isRecordedEvenThoughTheTransactionRolledBack() throws Exception {
        Transaction held = transaction(TransactionStatus.AUTHORIZED, PaymentType.DMS);
        when(acquiringClient.completeDms(any(), any(), any()))
                .thenThrow(new PaymentOutcomeUnknownException("No confirmation received from the acquirer"));

        mockMvc.perform(post("/api/v1/transactions/" + held.getId() + "/complete")
                        .header(HttpHeaders.AUTHORIZATION, headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":100.00}"))
                .andExpect(status().isBadGateway());

        assertThat(transactionRepository.findById(held.getId()).orElseThrow().getStatus())
                .isEqualTo(TransactionStatus.AUTHORIZED);
        AuditLog record = single("CAPTURE");
        assertThat(record.getOutcome()).isEqualTo(AuditOutcome.UNRESOLVED);
        assertThat(record.getDetails()).contains("unconfirmed", "reconcile");
    }

    // --- Отказы ---

    @Test
    void accessToAnotherCompanysTransaction_isRecordedAsDenied() throws Exception {
        Transaction foreign = transaction(TransactionStatus.SUCCESS, PaymentType.SMS, FOREIGN_TERMINAL_ID);

        mockMvc.perform(post("/api/v1/transactions/" + foreign.getId() + "/refund")
                        .header(HttpHeaders.AUTHORIZATION, headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":10.00}"))
                .andExpect(status().isForbidden());

        // Во всех сервисах такой отказ пишется как READ, чтобы находился одним поиском.
        AuditLog record = single("READ");
        assertThat(record.getOutcome()).isEqualTo(AuditOutcome.DENIED);
        assertThat(record.getEntityType()).isEqualTo("TERMINAL");
        assertThat(record.getEntityId()).isEqualTo(String.valueOf(FOREIGN_TERMINAL_ID));
        assertThat(record.getPerformedBy()).isEqualTo("head-user@test.com");
        assertThat(record.getCompanyId())
                .as("filed under the actor's company, never the one they reached for")
                .isEqualTo("test-company");
    }

    // Отказ не пишем под компанией того, кто спрашивал: её руководитель узнал бы о чужом заказе.
    @Test
    void statusOfAnotherCompanysOrder_isRecordedForGlobalReadersOnly() throws Exception {
        Transaction foreign = transaction(TransactionStatus.PENDING, PaymentType.SMS, FOREIGN_TERMINAL_ID);

        mockMvc.perform(get("/api/v1/transactions/" + foreign.getProviderOrderId() + "/status")
                        .header(HttpHeaders.AUTHORIZATION, headToken))
                .andExpect(status().isNotFound());

        AuditLog record = single("READ");
        assertThat(record.getOutcome()).isEqualTo(AuditOutcome.DENIED);
        assertThat(record.getEntityType()).isEqualTo("TERMINAL");
        assertThat(record.getEntityId()).isEqualTo(String.valueOf(FOREIGN_TERMINAL_ID));
        assertThat(record.getPerformedBy()).isEqualTo("head-user@test.com");
        assertThat(record.getCompanyId()).as("no company: only global readers see it").isNull();
        assertThat(record.getDetails()).contains(foreign.getProviderOrderId());
    }

    // --- Ссылки ---

    @Test
    void creatingAndCancellingLink_areRecorded() throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "merchantOrderId", "order-audit-1",
                "terminal", TERMINAL_ID,
                "amount", AMOUNT,
                "currency", "AZN",
                "description", "Audited link",
                "paymentType", "SMS",
                "usageType", "SINGLE"));

        String created = mockMvc.perform(post("/api/v1/payment-links")
                        .header(HttpHeaders.AUTHORIZATION, headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String linkId = objectMapper.readTree(created).get("id").asText();

        AuditLog createRecord = single("CREATE");
        assertThat(createRecord.getEntityType()).isEqualTo("PAYMENT_LINK");
        assertThat(createRecord.getEntityId()).isEqualTo(linkId);
        assertThat(createRecord.getDetails()).contains("100.00", "AZN", String.valueOf(TERMINAL_ID));

        mockMvc.perform(patch("/api/v1/payment-links/" + linkId)
                        .header(HttpHeaders.AUTHORIZATION, headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"CANCELED\"}"))
                .andExpect(status().isOk());

        assertThat(single("CANCEL").getDetails()).contains("ACTIVE -> CANCELED");

        // Правка уже отменённой ссылки не должна записаться как вторая отмена.
        mockMvc.perform(patch("/api/v1/payment-links/" + linkId)
                        .header(HttpHeaders.AUTHORIZATION, headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"description\":\"Edited after the cancel\"}"))
                .andExpect(status().isOk());

        single("CANCEL");
        assertThat(single("UPDATE").getDetails()).isEqualTo("Changed description");
    }

    // --- Сбой журнала не мешает возврату ---

    @Test
    void auditFailure_doesNotBreakRefund() throws Exception {
        Transaction paid = transaction(TransactionStatus.SUCCESS, PaymentType.SMS);
        when(acquiringClient.refund(any(), any(), any()))
                .thenReturn(new MoneyOperationResult("TRAN-99", "RID-99", "APPR-99", Map.of("status", "ok")));

        parkAuditTable();
        try {
            mockMvc.perform(post("/api/v1/transactions/" + paid.getId() + "/refund")
                            .header(HttpHeaders.AUTHORIZATION, headToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"amount\":100.00}"))
                    .andExpect(status().isOk());

            assertThat(transactionRepository.findById(paid.getId()).orElseThrow().getStatus())
                    .as("the money moved; only the journal was broken")
                    .isEqualTo(TransactionStatus.REFUNDED);
        } finally {
            restoreAuditTable();
        }
    }

    private static Terminal terminal(int id, String companyId) {
        return Terminal.builder()
                .id(id)
                .name("Terminal " + id)
                .login("TerminalSys/Admin").terminalRid("TID-Admin")
                .companyId(companyId)
                .build();
    }

    private Transaction transaction(TransactionStatus status, PaymentType paymentType) {
        return transaction(status, paymentType, TERMINAL_ID);
    }

    private Transaction transaction(TransactionStatus status, PaymentType paymentType, int terminalId) {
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
                .status(PaymentLinkStatus.ACTIVE)
                .build());

        return transactionRepository.save(Transaction.builder()
                .link(link)
                .ridByMerchant(UUID.randomUUID())
                .providerOrderId("ORD-" + key)
                .providerPassword("provider-password")
                .amount(AMOUNT)
                .refundedAmount(BigDecimal.ZERO)
                .status(status)
                .build());
    }

    private AuditLog single(String action) {
        List<AuditLog> records = auditLogs.findAll().stream()
                .filter(record -> action.equals(record.getAction()))
                .toList();
        assertThat(records).as("expected exactly one %s record, got %s", action, records.size()).hasSize(1);
        return records.getFirst();
    }

    // Таблицу переименовываем, а не удаляем: база общая, и другим тестам она нужна прежней.
    private void parkAuditTable() {
        jdbcTemplate.execute("ALTER TABLE audit_logs RENAME TO audit_logs_parked");
    }

    private void restoreAuditTable() {
        jdbcTemplate.execute("ALTER TABLE audit_logs_parked RENAME TO audit_logs");
    }
}
