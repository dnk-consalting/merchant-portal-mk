package az.millikart.pbl;

import az.millikart.common.security.CredentialCipher;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.emptyOrNullString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import az.millikart.common.security.JwtProvider;
import az.millikart.pbl.domain.PaymentLink;
import az.millikart.pbl.domain.PaymentLinkStatus;
import az.millikart.pbl.domain.PaymentType;
import az.millikart.pbl.domain.Terminal;
import az.millikart.pbl.domain.Transaction;
import az.millikart.pbl.domain.TransactionStatus;
import az.millikart.pbl.domain.UsageType;
import az.millikart.txpg.AcquiringClient;
import az.millikart.txpg.ProviderCredentials;
import az.millikart.pbl.provider.StubAcquirerConfig;
import az.millikart.pbl.repository.PaymentLinkRepository;
import az.millikart.pbl.service.StatusChangeAudit;
import az.millikart.pbl.scheduler.PaymentLinkScheduler;
import az.millikart.pbl.repository.TerminalRepository;
import az.millikart.pbl.repository.TransactionRepository;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@AutoConfigureMockMvc
@Import(StubAcquirerConfig.class)
class PaymentLinkIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JwtProvider jwtProvider;

    @Autowired
    private PaymentLinkRepository paymentLinkRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private ApplicationContext applicationContext;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private TerminalRepository terminalRepository;

    @Autowired
    private StatusChangeAudit statusChangeAudit;

    @Autowired
    private CredentialCipher credentialCipher;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    // По умолчанию эквайер отвечает успехом, тест может задать свой ответ.
    @Autowired
    private AcquiringClient acquiringClient;

    private static final int TERMINAL_ID = 123456789;
    // Терминалы сотрудника ищутся по этому id из токена.
    private static final String EMPLOYEE_ID = "55555555-5555-5555-5555-555555555555";
    private static final int SIBLING_TERMINAL_ID = 123456790;
    private static final int FOREIGN_TERMINAL_ID = 987654321;

    // Должно совпадать с pbl.link.default-ttl в тестовом yaml.
    private static final Duration DEFAULT_TTL = Duration.ofHours(24);

    // Такой Accept браузер отправляет вместе с формой.
    private static final String BROWSER_ACCEPT = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8";

    private String adminToken;
    private String headToken;
    private String employeeToken;
    private String auditorToken;
    private String globalAuditorToken;
    private String foreignToken;
    private String employeeWithoutCompanyToken;
    private String unknownRoleToken;

    @BeforeEach
    void cleanUp() {
        // Сам Mockito этот мок не сбрасывает: вызовы попали бы в проверки следующего теста.
        Mockito.reset(acquiringClient);

        transactionRepository.deleteAll();
        paymentLinkRepository.deleteAll();
        terminalRepository.deleteAll();
        jdbcTemplate.update("DELETE FROM user_terminals");
        CompanyCredentialsFixture.seed(jdbcTemplate, credentialCipher, "test-company", "other-company");

        Terminal terminal = Terminal.builder()
                .id(TERMINAL_ID)
                .name("Test Terminal")
                .login("TerminalSys/Admin").terminalRid("TID-Admin")
                .companyId("test-company")
                .build();
        terminalRepository.save(terminal);

        Terminal foreignTerminal = Terminal.builder()
                .id(FOREIGN_TERMINAL_ID)
                .name("Other Company Terminal")
                .login("TerminalSys/Other").terminalRid("TID-Other")
                .companyId("other-company")
                .build();
        terminalRepository.save(foreignTerminal);

        adminToken = createMockJwtToken("admin-user", "SYSTEM_ADMIN", null);
        headToken = createMockJwtToken("head-user", "COMPANY_HEAD", "test-company");
        employeeToken = createMockJwtToken(EMPLOYEE_ID, "COMPANY_EMPLOYEE", "test-company");
        jdbcTemplate.update("INSERT INTO user_terminals (user_id, terminal_id, assigned_by, assigned_at) VALUES (?, ?, ?, ?)",
                UUID.fromString(EMPLOYEE_ID), TERMINAL_ID, "head-user@test.com", java.sql.Timestamp.from(Instant.now()));
        auditorToken = createMockJwtToken("aud-user", "AUDITOR", "test-company");
        globalAuditorToken = createMockJwtToken("aud2", "AUDITOR", null);
        foreignToken = createMockJwtToken("other-user", "COMPANY_HEAD", "other-company");
        employeeWithoutCompanyToken = createMockJwtToken("emp-no-company", "COMPANY_EMPLOYEE", null);
        unknownRoleToken = createMockJwtToken("hacker-user", "HACKER", "test-company");
    }

    // С правом на DMS-ссылки: validCreateRequest создаёт именно такую.
    private String createMockJwtToken(String userId, String role, String companyId) {
        return "Bearer " + jwtProvider.generateToken(userId, userId + "@test.com", role, companyId, true);
    }

    private MockHttpServletRequestBuilder authed(MockHttpServletRequestBuilder builder, String token) {
        return builder.header(HttpHeaders.AUTHORIZATION, token);
    }

    // У многоразовой ссылки клиента не бывает.
    private ObjectNode validCreateRequest() {
        ObjectNode metadata = objectMapper.createObjectNode();
        metadata.put("campaign", "summer_sale");

        ObjectNode request = objectMapper.createObjectNode();
        request.put("merchantOrderId", "ORDER-12345");
        request.put("terminal", TERMINAL_ID);
        request.put("amount", new BigDecimal("1500.50"));
        request.put("currency", "AZN");
        request.put("description", "Payment for order #123456");
        request.put("paymentType", "DMS");
        request.put("usageType", "MULTIPLE");
        request.put("maxPayments", 25);
        request.set("metadata", metadata);
        return request;
    }

    private ObjectNode smsSingleCreateRequest() {
        ObjectNode request = objectMapper.createObjectNode();
        request.put("merchantOrderId", "ORDER-SMS-1");
        request.put("terminal", TERMINAL_ID);
        request.put("amount", new BigDecimal("1500.50"));
        request.put("currency", "AZN");
        request.put("paymentType", "SMS");
        request.put("usageType", "SINGLE");
        return request;
    }

    @Test
    void createPaymentLink_returns201WithBody() throws Exception {
        mockMvc.perform(authed(post("/api/v1/payment-links"), employeeToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validCreateRequest())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id", notNullValue()))
                .andExpect(jsonPath("$.terminal", is(123456789)))
                .andExpect(jsonPath("$.status", is("ACTIVE")))
                .andExpect(jsonPath("$.link", containsString("/open")))
                // У ссылки всегда должен быть срок.
                .andExpect(jsonPath("$.expiresAt", notNullValue()));
    }

    // Сотрудник работает только с назначенными терминалами. Соседний терминал своей компании для него чужой.
    @Test
    void employee_seesAndActsOnlyOnAssignedTerminals() throws Exception {
        terminalRepository.save(Terminal.builder()
                .id(SIBLING_TERMINAL_ID)
                .name("Sibling Terminal")
                .login("TerminalSys/Sibling").terminalRid("TID-Sibling")
                .companyId("test-company")
                .build());
        UUID ownLink = createLinkAndGetId(headToken);
        ObjectNode siblingRequest = validCreateRequest();
        siblingRequest.put("terminal", SIBLING_TERMINAL_ID);
        UUID siblingLink = UUID.fromString(objectMapper.readTree(mockMvc.perform(authed(post("/api/v1/payment-links"), headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(siblingRequest)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString()).get("id").asText());
        createTransaction(TERMINAL_ID, "TX-OWN");
        Transaction sibling = createTransaction(SIBLING_TERMINAL_ID, "TX-SIBLING");

        mockMvc.perform(authed(get("/api/v1/payment-links"), employeeToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(2)))
                .andExpect(jsonPath("$.content[0].terminal", is(TERMINAL_ID)))
                .andExpect(jsonPath("$.content[1].terminal", is(TERMINAL_ID)));
        mockMvc.perform(authed(get("/api/v1/payment-links"), headToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(4)));
        mockMvc.perform(authed(get("/api/v1/payment-links"), employeeToken).param("terminal", String.valueOf(SIBLING_TERMINAL_ID)))
                .andExpect(status().isForbidden());

        mockMvc.perform(authed(get("/api/v1/payment-links/{id}", ownLink), employeeToken))
                .andExpect(status().isOk());
        mockMvc.perform(authed(get("/api/v1/payment-links/{id}", siblingLink), employeeToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(authed(post("/api/v1/payment-links"), employeeToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(siblingRequest)))
                .andExpect(status().isForbidden());

        mockMvc.perform(authed(get("/api/v1/transactions"), employeeToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(1)))
                .andExpect(jsonPath("$.content[0].terminalId", is(TERMINAL_ID)));
        mockMvc.perform(authed(get("/api/v1/transactions/{id}", sibling.getId()), employeeToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(authed(get("/api/v1/transactions/{identifier}/status", sibling.getId()), employeeToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(authed(post("/api/v1/transactions/{id}/complete", sibling.getId()), employeeToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\": 10.00}"))
                .andExpect(status().isForbidden());

        Integer denials = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE outcome = 'DENIED' AND company_id = 'test-company' "
                        + "AND details LIKE '%not assigned to it%'", Integer.class);
        Assertions.assertTrue(denials != null && denials >= 1, "the head sees the employee's refused attempts");
    }

    // Для DMS-ссылки нужны и право пользователя, и разрешение терминала. Администратору право не нужно, разрешение —
    // нужно.
    @Test
    void dmsLinks_needTheUsersRightAndATerminalThatAllowsDms() throws Exception {
        String withoutRight = "Bearer " + jwtProvider.generateToken("head-no-dms", "head-no-dms@test.com",
                "COMPANY_HEAD", "test-company", false);
        String adminWithoutClaim = "Bearer " + jwtProvider.generateToken("admin-no-claim", "admin2@test.com",
                "SYSTEM_ADMIN", null);
        int deniedBefore = dmsDenials();

        mockMvc.perform(authed(post("/api/v1/payment-links"), withoutRight)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validCreateRequest())))
                .andExpect(status().isForbidden());
        Assertions.assertEquals(deniedBefore + 1, dmsDenials(), "the head sees the refused DMS link in the journal");
        mockMvc.perform(authed(post("/api/v1/payment-links"), withoutRight)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(smsSingleCreateRequest())))
                .andExpect(status().isCreated());
        mockMvc.perform(authed(post("/api/v1/payment-links"), adminWithoutClaim)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validCreateRequest())))
                .andExpect(status().isCreated());

        Terminal terminal = terminalRepository.findById(TERMINAL_ID).orElseThrow();
        terminal.setDmsAllowed(false);
        terminalRepository.save(terminal);
        for (String token : new String[] {headToken, adminToken}) {
            mockMvc.perform(authed(post("/api/v1/payment-links"), token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(validCreateRequest())))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message", containsString("DMS links are not allowed on terminal " + TERMINAL_ID)));
        }
        mockMvc.perform(authed(post("/api/v1/payment-links"), headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(smsSingleCreateRequest())))
                .andExpect(status().isCreated());
    }

    private int dmsDenials() {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE outcome = 'DENIED' AND entity_type = 'PAYMENT_LINK' "
                        + "AND entity_id = 'NEW' AND action = 'CREATE' AND company_id = 'test-company' "
                        + "AND details LIKE '%may not create DMS links%'", Integer.class);
        return count == null ? 0 : count;
    }

    @Test
    void createPaymentLink_asAuditor_returns403() throws Exception {
        mockMvc.perform(authed(post("/api/v1/payment-links"), auditorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validCreateRequest())))
                .andExpect(status().isForbidden());
    }

    @Test
    void createPaymentLink_companyMismatch_returns403() throws Exception {
        mockMvc.perform(authed(post("/api/v1/payment-links"), foreignToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validCreateRequest())))
                .andExpect(status().isForbidden());
    }

    @Test
    void createPaymentLink_withoutToken_returns401() throws Exception {
        mockMvc.perform(post("/api/v1/payment-links")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validCreateRequest())))
                .andExpect(status().isUnauthorized());
    }

    // Без логина и пароля компании ссылка не заработает, поэтому отказываем сразу при создании.
    @Test
    void createPaymentLink_companyWithoutCredentials_returns400() throws Exception {
        jdbcTemplate.update("UPDATE companies SET provider_login = NULL, provider_password = NULL WHERE id = 'test-company'");

        mockMvc.perform(authed(post("/api/v1/payment-links"), headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validCreateRequest())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("has no acquirer credentials")));
    }

    // Третий знак после точки — отказ: база молча округлила бы сумму.
    @ParameterizedTest
    @ValueSource(strings = {"10.555", "0.004"})
    void createPaymentLink_amountWithMoreThanTwoDecimals_returns400(String amount) throws Exception {
        ObjectNode request = validCreateRequest();
        request.put("amount", new BigDecimal(amount));

        mockMvc.perform(authed(post("/api/v1/payment-links"), headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("amount must have at most 17 integer digits and 2 decimal places")));

        Assertions.assertEquals(0, paymentLinkRepository.count());
    }

    @Test
    void updateAmount_withMoreThanTwoDecimals_returns400() throws Exception {
        PaymentLink link = linkFixture(UsageType.MULTIPLE, 5);

        patchLink(link.getId(), amountUpdate("10.555"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("amount must have at most 17 integer digits and 2 decimal places")));
        Assertions.assertEquals(0, new BigDecimal("100.00").compareTo(
                paymentLinkRepository.findById(link.getId()).orElseThrow().getAmount()));
    }

    // Слишком длинное описание — ошибка клиента (400), а не сбой базы (500).
    @Test
    void createPaymentLink_descriptionLongerThanTheColumn_returns400() throws Exception {
        ObjectNode request = validCreateRequest();
        request.put("description", "x".repeat(256));

        mockMvc.perform(authed(post("/api/v1/payment-links"), headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("description must be at most 255 characters")));

        Assertions.assertEquals(0, paymentLinkRepository.count());
    }

    // Отказ, а не молчаливый пропуск данных клиента.
    @Test
    void createPaymentLink_multiUseWithACustomer_returns400() throws Exception {
        ObjectNode request = validCreateRequest();
        request.set("customer", objectMapper.createObjectNode().put("fullName", "John Doe"));

        mockMvc.perform(authed(post("/api/v1/payment-links"), headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("customer can only be set on a single-use link")));
    }

    // Храним как +994XXXXXXXXX: провайдеру код страны и номер нужны отдельно.
    @Test
    void createPaymentLink_customerPhone_isNormalizedOrRefused() throws Exception {
        ObjectNode request = smsSingleCreateRequest();
        request.put("description", "Phone fixture");
        request.set("customer", objectMapper.createObjectNode().put("fullName", "Test Testov")
                .put("email", "test@test.az").put("phone", "0 (70) 330-10-25"));
        String body = mockMvc.perform(authed(post("/api/v1/payment-links"), headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(objectMapper.readTree(body).get("id").asText());
        Assertions.assertEquals("+994703301025", paymentLinkRepository.findById(id).orElseThrow().getCustomerPhone());

        request.set("customer", objectMapper.createObjectNode().put("phone", "+7 999 123 45 67"));
        mockMvc.perform(authed(post("/api/v1/payment-links"), headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("customer.phone must be an Azerbaijani number: +994 and 9 digits")));
    }

    // Заказ создаётся на терминале провайдера: без его номера ссылка не заработает.
    @Test
    void createPaymentLink_terminalWithoutProviderNumber_returns400() throws Exception {
        jdbcTemplate.update("UPDATE terminals SET terminal_rid = NULL WHERE id = ?", TERMINAL_ID);

        mockMvc.perform(authed(post("/api/v1/payment-links"), headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validCreateRequest())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("has no provider terminal number")));
    }

    @Test
    void createPaymentLink_missingTerminal_returns400() throws Exception {
        ObjectNode request = validCreateRequest();
        request.remove("terminal");

        mockMvc.perform(authed(post("/api/v1/payment-links"), headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void getPaymentLink_returnsLink() throws Exception {
        UUID id = createLinkAndGetId(headToken);

        mockMvc.perform(authed(get("/api/v1/payment-links/{id}", id), employeeToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id", is(id.toString())))
                .andExpect(jsonPath("$.amount", is(1500.50)));
    }

    @Test
    void getPaymentLink_companyMismatch_returns403() throws Exception {
        UUID id = createLinkAndGetId(headToken);

        mockMvc.perform(authed(get("/api/v1/payment-links/{id}", id), foreignToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void listPaymentLinks_returnsPagedResult() throws Exception {
        createLinkAndGetId(headToken);

        mockMvc.perform(authed(get("/api/v1/payment-links"), headToken)
                        .param("page", "0")
                        .param("size", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(1)));
    }

    // Неверные page и size исправляем: они не должны давать 500 или выгружать всю таблицу.
    @Test
    void listPaymentLinks_outOfRangePageParameters_areClamped() throws Exception {
        createLinkAndGetId(headToken);

        mockMvc.perform(authed(get("/api/v1/payment-links"), headToken)
                        .param("page", "-1")
                        .param("size", "0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.number", is(0)))
                .andExpect(jsonPath("$.size", is(1)))
                .andExpect(jsonPath("$.content.length()", is(1)));
        mockMvc.perform(authed(get("/api/v1/payment-links"), headToken)
                        .param("size", "100000"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.size", is(200)));
    }

    @Test
    void listPaymentLinks_forForeignCompany_returnsEmpty() throws Exception {
        createLinkAndGetId(headToken);

        mockMvc.perform(authed(get("/api/v1/payment-links"), foreignToken)
                        .param("page", "0")
                        .param("size", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(0)));
    }

    @Test
    void updatePaymentLink_appliesChanges() throws Exception {
        UUID id = createLinkAndGetId(headToken);

        ObjectNode update = objectMapper.createObjectNode();
        update.put("amount", new BigDecimal("1600.00"));
        update.put("status", "CANCELED");

        mockMvc.perform(authed(patch("/api/v1/payment-links/{id}", id), employeeToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(update)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.amount", is(1600.00)))
                .andExpect(jsonPath("$.status", is("CANCELED")));
    }

    // --- Правка созданной ссылки ---

    // Пока ссылку не пытались оплатить, сумму можно менять.
    @Test
    void updateAmount_onLinkWithoutTransactions_isApplied() throws Exception {
        PaymentLink link = linkFixture(UsageType.MULTIPLE, 5, Instant.now().plus(DEFAULT_TTL));

        patchLink(link.getId(), amountUpdate("250.00"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.amount", is(250.00)));

        Assertions.assertEquals(0, new BigDecimal("250.00")
                .compareTo(paymentLinkRepository.findById(link.getId()).orElseThrow().getAmount()));
    }

    // После попытки оплаты сумму менять нельзя, даже при PENDING: плательщик уже видит цену.
    @ParameterizedTest(name = "amount is frozen by a {0} attempt")
    @EnumSource(value = TransactionStatus.class,
            names = {"PENDING", "AUTHORIZED", "SUCCESS", "PARTIALLY_REFUNDED", "REFUNDED"})
    void updateAmount_onLinkWithAnAttempt_returns400(TransactionStatus status) throws Exception {
        PaymentLink link = linkFixture(UsageType.MULTIPLE, 5, Instant.now().plus(DEFAULT_TTL));
        attemptFixture(link, status);

        patchLink(link.getId(), amountUpdate("250.00"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("already has payments")));

        Assertions.assertEquals(0, new BigDecimal("100.00")
                .compareTo(paymentLinkRepository.findById(link.getId()).orElseThrow().getAmount()));
    }

    // Неудавшаяся попытка сумму не замораживает.
    @Test
    void updateAmount_onLinkWithOnlyFailedAttempts_isApplied() throws Exception {
        PaymentLink link = linkFixture(UsageType.MULTIPLE, 5, Instant.now().plus(DEFAULT_TTL));
        attemptFixture(link, TransactionStatus.FAILED);
        attemptFixture(link, TransactionStatus.FAILED);

        patchLink(link.getId(), amountUpdate("250.00"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.amount", is(250.00)));
    }

    // Портал присылает всю форму: та же сумма — не правка и не повод для отказа.
    @Test
    void updateAmount_withTheSameValueOnAPaidLink_returns200() throws Exception {
        PaymentLink link = linkFixture(UsageType.MULTIPLE, 5, Instant.now().plus(DEFAULT_TTL));
        attemptFixture(link, TransactionStatus.SUCCESS);

        ObjectNode update = amountUpdate("100.00");
        update.put("description", "Edited while paid");

        patchLink(link.getId(), update)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.description", is("Edited while paid")));
    }

    // Вернуть в ACTIVE можно только отменённую ссылку, пока её срок не истёк.
    @Test
    void updateStatus_canceledToActive_withFutureExpiry_returns200() throws Exception {
        PaymentLink link = linkFixtureInStatus(PaymentLinkStatus.CANCELED, Instant.now().plus(DEFAULT_TTL));

        patchLink(link.getId(), statusUpdate("ACTIVE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("ACTIVE")));

        Assertions.assertEquals(PaymentLinkStatus.ACTIVE,
                paymentLinkRepository.findById(link.getId()).orElseThrow().getStatus());
    }

    // Иначе появится активная ссылка, которую нельзя оплатить.
    @Test
    void updateStatus_canceledToActive_withPastExpiry_returns400() throws Exception {
        PaymentLink link = linkFixtureInStatus(PaymentLinkStatus.CANCELED, Instant.now().minus(Duration.ofMinutes(1)));

        patchLink(link.getId(), statusUpdate("ACTIVE"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("expiresAt")));

        Assertions.assertEquals(PaymentLinkStatus.CANCELED,
                paymentLinkRepository.findById(link.getId()).orElseThrow().getStatus());
    }

    // Новый срок применяется раньше статуса, поэтому хватает одного запроса.
    @Test
    void updateStatus_canceledToActive_withANewExpiryInTheSameRequest_returns200() throws Exception {
        PaymentLink link = linkFixtureInStatus(PaymentLinkStatus.CANCELED, Instant.now().minus(Duration.ofMinutes(1)));
        Instant revived = Instant.now().plus(Duration.ofDays(5)).truncatedTo(ChronoUnit.SECONDS);

        ObjectNode update = statusUpdate("ACTIVE");
        update.put("expiresAt", revived.toString());

        patchLink(link.getId(), update)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("ACTIVE")));

        PaymentLink stored = paymentLinkRepository.findById(link.getId()).orElseThrow();
        Assertions.assertEquals(PaymentLinkStatus.ACTIVE, stored.getStatus());
        Assertions.assertEquals(revived, stored.getExpiresAt());
    }

    // Иначе срок и лимит платежей можно было бы обойти одной правкой.
    @ParameterizedTest(name = "{0} -> ACTIVE is refused")
    @EnumSource(value = PaymentLinkStatus.class, names = {"EXPIRED", "COMPLETED"})
    void updateStatus_toActive_fromADeadStatus_returns400(PaymentLinkStatus from) throws Exception {
        PaymentLink link = linkFixtureInStatus(from, Instant.now().plus(DEFAULT_TTL));

        patchLink(link.getId(), statusUpdate("ACTIVE"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString(from + " to ACTIVE")));

        Assertions.assertEquals(from, paymentLinkRepository.findById(link.getId()).orElseThrow().getStatus());
    }

    // Из COMPLETED ссылка никуда не переходит, отменить её тоже нельзя.
    @Test
    void updateStatus_completedToCanceled_returns400() throws Exception {
        PaymentLink link = linkFixtureInStatus(PaymentLinkStatus.COMPLETED, Instant.now().plus(DEFAULT_TTL));

        patchLink(link.getId(), statusUpdate("CANCELED"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("COMPLETED to CANCELED")));

        Assertions.assertEquals(PaymentLinkStatus.COMPLETED,
                paymentLinkRepository.findById(link.getId()).orElseThrow().getStatus());
    }

    // Отменить можно и активную, и истёкшую ссылку.
    @ParameterizedTest(name = "{0} -> CANCELED is allowed")
    @EnumSource(value = PaymentLinkStatus.class, names = {"ACTIVE", "EXPIRED"})
    void updateStatus_toCanceled_returns200(PaymentLinkStatus from) throws Exception {
        PaymentLink link = linkFixtureInStatus(from, Instant.now().plus(DEFAULT_TTL));

        patchLink(link.getId(), statusUpdate("CANCELED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("CANCELED")));

        Assertions.assertEquals(PaymentLinkStatus.CANCELED,
                paymentLinkRepository.findById(link.getId()).orElseThrow().getStatus());
    }

    // Тот же статус — не правка, даже если из него нельзя выйти.
    @ParameterizedTest(name = "{0} -> {0} is a no-op")
    @EnumSource(PaymentLinkStatus.class)
    void updateStatus_toTheCurrentStatus_returns200(PaymentLinkStatus current) throws Exception {
        PaymentLink link = linkFixtureInStatus(current, Instant.now().plus(DEFAULT_TTL));

        patchLink(link.getId(), statusUpdate(current.name()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is(current.name())));

        Assertions.assertEquals(current, paymentLinkRepository.findById(link.getId()).orElseThrow().getStatus());
    }

    // Иначе ссылка показала бы «использовано 3 из 2».
    @Test
    void updateMaxPayments_belowTheSuccessfulPayments_returns400() throws Exception {
        PaymentLink link = linkFixture(UsageType.MULTIPLE, 5, Instant.now().plus(DEFAULT_TTL));
        attemptFixture(link, TransactionStatus.SUCCESS);
        attemptFixture(link, TransactionStatus.SUCCESS);
        attemptFixture(link, TransactionStatus.SUCCESS);

        ObjectNode update = objectMapper.createObjectNode();
        update.put("maxPayments", 2);

        patchLink(link.getId(), update)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("2")))
                .andExpect(jsonPath("$.message", containsString("3")));

        Assertions.assertEquals(5, paymentLinkRepository.findById(link.getId()).orElseThrow().getMaxPayments());
    }

    // Так мерчант может закрыть ссылку на уже принятых платежах.
    @Test
    void updateMaxPayments_equalToTheSuccessfulPayments_returns200() throws Exception {
        PaymentLink link = linkFixture(UsageType.MULTIPLE, 5, Instant.now().plus(DEFAULT_TTL));
        attemptFixture(link, TransactionStatus.SUCCESS);
        attemptFixture(link, TransactionStatus.SUCCESS);

        ObjectNode update = objectMapper.createObjectNode();
        update.put("maxPayments", 2);

        patchLink(link.getId(), update)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.maxPayments", is(2)));
    }

    // Чужую ссылку нельзя ни править, ни отменять.
    @Test
    void headOfAnotherCompany_cannotEditOrCancelALink() throws Exception {
        UUID id = createLinkAndGetId(headToken);

        for (ObjectNode attempt : List.of(amountUpdate("1.00"), statusUpdate("CANCELED"))) {
            mockMvc.perform(authed(patch("/api/v1/payment-links/{id}", id), foreignToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(attempt)))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.message", is("Access denied to terminal: " + TERMINAL_ID)));
        }

        PaymentLink after = paymentLinkRepository.findById(id).orElseThrow();
        Assertions.assertEquals(PaymentLinkStatus.ACTIVE, after.getStatus());
        Assertions.assertEquals(0, new BigDecimal("1500.50").compareTo(after.getAmount()));
    }

    // Чужой холд списать нельзя: отказ должен быть до обращения к эквайеру.
    @Test
    void headOfAnotherCompany_cannotCaptureAHold() throws Exception {
        Transaction hold = createTransaction(TERMINAL_ID, "TX-FOREIGN-CAPTURE", TransactionStatus.AUTHORIZED);

        mockMvc.perform(authed(post("/api/v1/transactions/{id}/complete", hold.getId()), foreignToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\": 100.00}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message", is("Access denied to terminal: " + TERMINAL_ID)));

        verify(acquiringClient, never()).completeDms(anyString(), any(), any());
        verify(acquiringClient, never()).getOrderStatus(anyString(), anyString(), any());
        Assertions.assertEquals(TransactionStatus.AUTHORIZED,
                transactionRepository.findById(hold.getId()).orElseThrow().getStatus());
    }

    private ResultActions patchLink(UUID id, ObjectNode body) throws Exception {
        return mockMvc.perform(authed(patch("/api/v1/payment-links/{id}", id), headToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    private ObjectNode amountUpdate(String amount) {
        ObjectNode update = objectMapper.createObjectNode();
        update.put("amount", new BigDecimal(amount));
        return update;
    }

    private ObjectNode statusUpdate(String status) {
        ObjectNode update = objectMapper.createObjectNode();
        update.put("status", status);
        return update;
    }

    // Сравниваем адрес целиком: проверка по части не заметила бы ошибку в его сборке.
    @Test
    void openPaymentLink_redirectsToProvider() throws Exception {
        UUID id = createLinkAndGetId(headToken);

        String location = mockMvc.perform(post("/api/v1/payment-links/{id}/open", id))
                .andExpect(status().isSeeOther())
                .andReturn().getResponse().getHeader("Location");

        Transaction attempt = transactionRepository.findAll().getFirst();
        Assertions.assertEquals("https://gateway.txpg.example.com/pay?id=" + attempt.getProviderOrderId()
                + "&password=" + attempt.getProviderPassword(), location);
    }

    // Адрес открывают и боты мессенджеров: GET и HEAD не должны создавать заказ, иначе плательщик получит отказ.
    @Test
    void paymentPage_forPreviewBots_createsNoOrderAndNoAttempt() throws Exception {
        UUID id = createLinkAndGetId(headToken);

        for (String userAgent : List.of("TelegramBot (like TwitterBot)", "WhatsApp/2.24.6.77 A")) {
            mockMvc.perform(get("/api/v1/payment-links/{id}/open", id).header(HttpHeaders.USER_AGENT, userAgent))
                    .andExpect(status().isOk())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                    .andExpect(content().string(containsString("1500.50 AZN")))
                    .andExpect(content().string(containsString("method=\"post\"")));
        }
        mockMvc.perform(head("/api/v1/payment-links/{id}/open", id))
                .andExpect(status().isOk());

        verify(acquiringClient, never()).createEcomOrder(any(), any(), any(), any(), anyString());
        Assertions.assertEquals(0, transactionRepository.count());
    }

    // Просмотр страницы не меняет статус: его меняет только кнопка оплаты.
    @Test
    void paymentPage_ofAnExpiredLink_isUnavailableAndChangesNothing() throws Exception {
        PaymentLink link = linkFixture(UsageType.SINGLE, null, Instant.now().minus(Duration.ofHours(1)));

        mockMvc.perform(get("/api/v1/payment-links/{id}/open", link.getId()))
                .andExpect(status().isNotFound())
                .andExpect(content().string(containsString("not available")))
                .andExpect(content().string(not(containsString("method=\"post\""))));

        Assertions.assertEquals(PaymentLinkStatus.ACTIVE,
                paymentLinkRepository.findById(link.getId()).orElseThrow().getStatus());
    }

    // Страница открыта всем, у кого есть адрес, поэтому данных клиента на ней быть не должно.
    @Test
    void paymentPage_showsTheAmountButNoCustomerData() throws Exception {
        PaymentLink link = linkFixture(UsageType.SINGLE, null);
        link.setCustomerName("Aysel Mammadova");
        link.setCustomerEmail("aysel@example.az");
        link.setCustomerPhone("+994501234567");
        paymentLinkRepository.save(link);

        mockMvc.perform(get("/api/v1/payment-links/{id}/open", link.getId()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("100.00 AZN")))
                .andExpect(content().string(containsString("Reopen fixture")))
                .andExpect(content().string(not(containsString("Aysel"))))
                .andExpect(content().string(not(containsString("aysel@example.az"))))
                .andExpect(content().string(not(containsString("501234567"))));
    }

    // Длинный User-Agent обрезается: иначе запись падает, когда заказ у провайдера уже создан.
    @Test
    void openPaymentLink_withAnOverlongUserAgent_stillRedirects() throws Exception {
        UUID id = createLinkAndGetId(headToken);
        String userAgent = "Mozilla/5.0 " + "x".repeat(600);

        mockMvc.perform(post("/api/v1/payment-links/{id}/open", id).header(HttpHeaders.USER_AGENT, userAgent))
                .andExpect(status().isSeeOther());

        Transaction attempt = transactionRepository.findAll().getFirst();
        Assertions.assertEquals(userAgent.substring(0, 512), attempt.getUserAgent());
    }

    // Вызов к эквайеру не ушёл: это 503 «попробуйте позже», а не 500.
    @Test
    void openPaymentLink_withTheCircuitOpen_isServiceUnavailable() throws Exception {
        UUID id = createLinkAndGetId(headToken);
        Mockito.doThrow(io.github.resilience4j.circuitbreaker.CallNotPermittedException.createCallNotPermittedException(
                        io.github.resilience4j.circuitbreaker.CircuitBreaker.ofDefaults("acquiring")))
                .when(acquiringClient).createEcomOrder(any(), any(), any(), any(), any());

        mockMvc.perform(post("/api/v1/payment-links/{id}/open", id))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status", is(503)))
                .andExpect(jsonPath("$.message", containsString("nothing was sent")));
    }

    // Неверный параметр — ошибка клиента: 400 с именем параметра, а не 500.
    @Test
    void aParameterOfTheWrongType_isABadRequest() throws Exception {
        mockMvc.perform(get("/api/v1/transactions/not-a-uuid")
                        .header(HttpHeaders.AUTHORIZATION, headToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("Parameter 'id' has an invalid value")));
        mockMvc.perform(get("/api/v1/payment-links").param("status", "FOO")
                        .header(HttpHeaders.AUTHORIZATION, headToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("Parameter 'status' has an invalid value")));
    }

    @Test
    void openPaymentLink_sendsTheCompanyCredentialsToTheProvider() throws Exception {
        UUID id = createLinkAndGetId(headToken);

        mockMvc.perform(post("/api/v1/payment-links/{id}/open", id))
                .andExpect(status().isSeeOther());

        verify(acquiringClient).createEcomOrder(any(),
                eq(new ProviderCredentials(CompanyCredentialsFixture.loginOf("test-company"),
                        CompanyCredentialsFixture.passwordOf("test-company"))),
                eq("TID-Admin"), any(), anyString());
    }

    // --- Пароль заказа не попадает в лог и в ответ эквайера в базе ---

    // Пароль хранится только в provider_password. Смотрим саму колонку provider_response, чтобы его ничто не скрыло.
    @Test
    void openPaymentLink_storesThePasswordInItsOwnColumnOnly() throws Exception {
        UUID id = createLinkAndGetId(headToken);

        mockMvc.perform(post("/api/v1/payment-links/{id}/open", id))
                .andExpect(status().isSeeOther());

        Transaction pending = transactionRepository.findAll().getFirst();
        Assertions.assertFalse(pending.getProviderPassword() == null || pending.getProviderPassword().isBlank(),
                "provider_password is where the password belongs");
        Map<String, Object> providerResponse = pending.getProviderResponse();
        Assertions.assertFalse(providerResponse.containsKey("password"), "no password in provider_response: " + providerResponse);
        Assertions.assertNotNull(providerResponse.get("hppUrl"), "the rest of the answer stays: " + providerResponse);
        Assertions.assertNotNull(providerResponse.get("id"));
        Assertions.assertNotNull(providerResponse.get("status"));

        String rawColumn = jdbcTemplate.queryForObject(
                "SELECT provider_response FROM transactions WHERE id = ?", String.class, pending.getId());
        Assertions.assertFalse(rawColumn.contains("password"), "raw provider_response: " + rawColumn);
        Assertions.assertFalse(rawColumn.contains(pending.getProviderPassword()), "raw provider_response: " + rawColumn);
    }

    // Адрес перехода содержит пароль, поэтому в лог целиком его писать нельзя.
    @Test
    void openPaymentLink_redirectCarriesThePassword_butNoLogLineDoes() throws Exception {
        UUID id = createLinkAndGetId(headToken);
        ListAppender<ILoggingEvent> logEvents = new ListAppender<>();
        logEvents.start();
        Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        root.addAppender(logEvents);
        try {
            String location = mockMvc.perform(post("/api/v1/payment-links/{id}/open", id))
                    .andExpect(status().isSeeOther())
                    .andReturn().getResponse().getHeader("Location");

            Transaction pending = transactionRepository.findAll().getFirst();
            String password = pending.getProviderPassword();
            Assertions.assertNotNull(location);
            Assertions.assertTrue(location.contains("password=" + password), "the payer's redirect needs the password: " + location);

            List<String> offending = logEvents.list.stream()
                    .map(ILoggingEvent::getFormattedMessage)
                    .filter(message -> message.contains(password))
                    .toList();
            Assertions.assertTrue(offending.isEmpty(), "the order password reached the log: " + offending);
            // Запись в логе должна быть: на пустом логе проверка выше ничего не значит.
            Assertions.assertTrue(logEvents.list.stream().map(ILoggingEvent::getFormattedMessage)
                            .anyMatch(message -> message.startsWith("Link " + id + " opened: ")
                                    && message.contains(pending.getProviderOrderId())),
                    "the opening itself must still be logged, with the provider order and without the password");
        } finally {
            root.detachAppender(logEvents);
        }
    }

    // Пароль приходит с каждым ответом о статусе, и вырезать его нужно каждый раз.
    @Test
    void checkStatus_payloadWithPassword_storesItWithoutThePassword() throws Exception {
        Transaction pending = createTransaction(TERMINAL_ID, "TX-POLL-PASSWORD", TransactionStatus.PENDING);
        doReturn(Map.of(
                "id", 11338,
                "hppUrl", "https://test.millikart.az:8004",
                "password", "1h1pq153fk8xk",
                "status", "FullyPaid",
                "ridByMerchant", "123123871283618376123",
                "amount", 5))
                .when(acquiringClient).getOrderStatus(anyString(), anyString(), any());

        mockMvc.perform(authed(get("/api/v1/transactions/{identifier}/status", pending.getId()), headToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("SUCCESS")));

        Map<String, Object> stored = transactionRepository.findById(pending.getId()).orElseThrow().getProviderResponse();
        Assertions.assertFalse(stored.containsKey("password"), "no password in provider_response: " + stored);
        Assertions.assertEquals("FullyPaid", stored.get("status"));
        Assertions.assertEquals("https://test.millikart.az:8004", stored.get("hppUrl"));
        Assertions.assertEquals("123123871283618376123", stored.get("ridByMerchant"));
        Assertions.assertEquals("11338", String.valueOf(stored.get("id")));
        Assertions.assertEquals("PAID", stored.get("mpStatusOutcome"), "this service's own markers stay: " + stored);

        String rawColumn = jdbcTemplate.queryForObject(
                "SELECT provider_response FROM transactions WHERE id = ?", String.class, pending.getId());
        Assertions.assertFalse(rawColumn.contains("1h1pq153fk8xk"), "raw provider_response: " + rawColumn);
    }

    // В старых записях пароль мог остаться: следующая проверка статуса должна его убрать.
    @Test
    void checkStatus_emptyAnswer_keepsThePreviousPayloadWithoutThePassword() throws Exception {
        Transaction pending = createTransaction(TERMINAL_ID, "TX-LEGACY-PASSWORD", TransactionStatus.PENDING);
        pending.setProviderResponse(Map.of(
                "hppUrl", "https://test.millikart.az:8004",
                "status", "Preparing",
                "password", "legacy-secret"));
        transactionRepository.save(pending);
        doReturn(null)
                .when(acquiringClient).getOrderStatus(anyString(), anyString(), any());

        mockMvc.perform(authed(get("/api/v1/transactions/{identifier}/status", pending.getId()), headToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("PENDING")));

        Map<String, Object> stored = transactionRepository.findById(pending.getId()).orElseThrow().getProviderResponse();
        Assertions.assertFalse(stored.containsKey("password"), "the old password must not be copied forward: " + stored);
        Assertions.assertEquals("https://test.millikart.az:8004", stored.get("hppUrl"), "the rest of the old payload survives");
        Assertions.assertEquals("Preparing", stored.get("status"));
        Assertions.assertEquals("UNKNOWN", stored.get("mpStatusOutcome"));
    }

    // Если статус у эквайера незнакомый, списывать нельзя.
    @Test
    void completeDms_pendingAndProviderSaysUnknownStatus_returns400AndDoesNotCapture() throws Exception {
        Transaction pending = createTransaction(TERMINAL_ID, "DMS-UNKNOWN", TransactionStatus.PENDING);
        doReturn(Map.of("status", "Settled"))
                .when(acquiringClient).getOrderStatus(anyString(), anyString(), any());

        ObjectNode complete = objectMapper.createObjectNode();
        complete.put("amount", new BigDecimal("100.00"));

        mockMvc.perform(authed(post("/api/v1/transactions/{id}/complete", pending.getId()), headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(complete)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("has not been authorized by the acquirer yet")));

        verify(acquiringClient, never()).completeDms(anyString(), any(), any());
        Assertions.assertEquals(TransactionStatus.PENDING,
                transactionRepository.findById(pending.getId()).orElseThrow().getStatus());
    }

    @Test
    void completeDmsAndRefundFlow() throws Exception {
        UUID id = createLinkAndGetId(headToken);

        mockMvc.perform(post("/api/v1/payment-links/{id}/open", id))
                .andExpect(status().isSeeOther());

        List<Transaction> transactions = transactionRepository.findAll();
        Transaction pending = transactions.getFirst();

        pending.setStatus(TransactionStatus.AUTHORIZED);
        transactionRepository.save(pending);

        ObjectNode complete = objectMapper.createObjectNode();
        complete.put("amount", new BigDecimal("1500.50"));

        mockMvc.perform(authed(post("/api/v1/transactions/{id}/complete", pending.getId()), employeeToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(complete)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("ACTIVE")));

        // Сотруднику возврат недоступен.
        ObjectNode refund = objectMapper.createObjectNode();
        refund.put("amount", new BigDecimal("500.00"));
        refund.put("reason", "Customer request");

        mockMvc.perform(authed(post("/api/v1/transactions/{id}/refund", pending.getId()), employeeToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(refund)))
                .andExpect(status().isForbidden());

        // Руководителю возврат доступен. Заглушка эквайера должна прислать подтверждение, иначе возврат не пройдёт.
        mockMvc.perform(authed(post("/api/v1/transactions/{id}/refund", pending.getId()), headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(refund)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("PARTIALLY_REFUNDED")))
                .andExpect(jsonPath("$.amount", is(500.00)))
                .andExpect(jsonPath("$.acquirerReference", not(emptyOrNullString())))
                .andExpect(jsonPath("$.refundId", not(emptyOrNullString())));

        Map<String, Object> providerResponse = transactionRepository.findById(pending.getId()).orElseThrow().getProviderResponse();
        Assertions.assertInstanceOf(Map.class, providerResponse.get("mpCapture"), "stub capture leaves evidence: " + providerResponse);
        Assertions.assertNotNull(((Map<?, ?>) providerResponse.get("mpCapture")).get("ridByPmo"));
        Assertions.assertInstanceOf(List.class, providerResponse.get("mpRefunds"), "stub refund leaves evidence: " + providerResponse);
        Assertions.assertEquals(1, ((List<?>) providerResponse.get("mpRefunds")).size());
    }

    @Test
    void smsPayment_statusCheckMovesTransactionAndLinkToTerminalState() throws Exception {
        String response = mockMvc.perform(authed(post("/api/v1/payment-links"), headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(smsSingleCreateRequest())))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(objectMapper.readTree(response).get("id").asText());

        mockMvc.perform(post("/api/v1/payment-links/{id}/open", id))
                .andExpect(status().isSeeOther());

        Transaction pending = transactionRepository.findAll().getFirst();

        mockMvc.perform(authed(get("/api/v1/transactions/{identifier}/status", pending.getProviderOrderId()), headToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("SUCCESS")));

        Transaction settled = transactionRepository.findById(pending.getId()).orElseThrow();
        Assertions.assertEquals(TransactionStatus.SUCCESS, settled.getStatus());

        PaymentLink link = paymentLinkRepository.findById(id).orElseThrow();
        Assertions.assertEquals(PaymentLinkStatus.COMPLETED, link.getStatus());
    }

    @Test
    void listTransactions_asCompanyHead_returnsOnlyOwnCompanyTransactions() throws Exception {
        Transaction own = createTransaction(TERMINAL_ID, "TX-OWN");
        createTransaction(FOREIGN_TERMINAL_ID, "TX-FOREIGN");

        mockMvc.perform(authed(get("/api/v1/transactions"), headToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(1)))
                .andExpect(jsonPath("$.content.length()", is(1)))
                .andExpect(jsonPath("$.content[0].id", is(own.getId().toString())))
                .andExpect(jsonPath("$.content[0].terminalId", is(TERMINAL_ID)));
    }

    @Test
    void listTransactions_asSystemAdmin_returnsAll() throws Exception {
        createTransaction(TERMINAL_ID, "TX-OWN");
        createTransaction(FOREIGN_TERMINAL_ID, "TX-FOREIGN");

        mockMvc.perform(authed(get("/api/v1/transactions"), adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(2)))
                .andExpect(jsonPath("$.content.length()", is(2)));
    }

    @Test
    void listTransactions_asAuditorWithoutCompany_returnsAll() throws Exception {
        createTransaction(TERMINAL_ID, "TX-OWN");
        createTransaction(FOREIGN_TERMINAL_ID, "TX-FOREIGN");

        mockMvc.perform(authed(get("/api/v1/transactions"), globalAuditorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(2)))
                .andExpect(jsonPath("$.content.length()", is(2)));
    }

    @Test
    void listTransactions_asEmployeeWithoutCompany_returnsEmpty() throws Exception {
        createTransaction(TERMINAL_ID, "TX-OWN");

        mockMvc.perform(authed(get("/api/v1/transactions"), employeeWithoutCompanyToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(0)))
                .andExpect(jsonPath("$.content.length()", is(0)));
    }

    @Test
    void listTransactions_outOfRangePageParameters_areClamped() throws Exception {
        createTransaction(TERMINAL_ID, "TX-OWN");

        mockMvc.perform(authed(get("/api/v1/transactions"), headToken)
                        .param("page", "-1")
                        .param("size", "0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.number", is(0)))
                .andExpect(jsonPath("$.size", is(1)))
                .andExpect(jsonPath("$.content.length()", is(1)));
        mockMvc.perform(authed(get("/api/v1/transactions"), headToken)
                        .param("size", "100000"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.size", is(200)));
    }

    @Test
    void listTransactions_withUnknownRole_returns403() throws Exception {
        createTransaction(TERMINAL_ID, "TX-OWN");

        mockMvc.perform(authed(get("/api/v1/transactions"), unknownRoleToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void listTransactions_withoutToken_returns401() throws Exception {
        mockMvc.perform(get("/api/v1/transactions"))
                .andExpect(status().isUnauthorized());
    }

    // --- Операции по ссылке ---

    // Руководитель должен видеть операции своей компании, а не получать 403.
    @Test
    void getLinkTransactions_asCompanyHead_returnsTransactions() throws Exception {
        Transaction tx = createTransaction(TERMINAL_ID, "TX-LINK-OWN");

        mockMvc.perform(authed(get("/api/v1/payment-links/{id}/transactions", tx.getLink().getId()), headToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()", is(1)))
                .andExpect(jsonPath("$[0].id", is(tx.getId().toString())))
                .andExpect(jsonPath("$[0].terminalId", is(TERMINAL_ID)));
    }

    @Test
    void getLinkTransactions_asForeignCompany_returns403() throws Exception {
        Transaction tx = createTransaction(TERMINAL_ID, "TX-LINK-OWN");

        mockMvc.perform(authed(get("/api/v1/payment-links/{id}/transactions", tx.getLink().getId()), foreignToken))
                .andExpect(status().isForbidden());
    }

    // У аудитора нет компании, он видит операции всех.
    @Test
    void getLinkTransactions_asGlobalAuditor_returnsTransactions() throws Exception {
        Transaction tx = createTransaction(FOREIGN_TERMINAL_ID, "TX-LINK-FOREIGN");

        mockMvc.perform(authed(get("/api/v1/payment-links/{id}/transactions", tx.getLink().getId()), globalAuditorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()", is(1)))
                .andExpect(jsonPath("$[0].id", is(tx.getId().toString())));
    }

    @Test
    void getLinkTransactions_withUnknownRole_returns403() throws Exception {
        Transaction tx = createTransaction(TERMINAL_ID, "TX-LINK-OWN");

        mockMvc.perform(authed(get("/api/v1/payment-links/{id}/transactions", tx.getLink().getId()), unknownRoleToken))
                .andExpect(status().isForbidden());
    }

    // --- Статус операции доступен только мерчанту ---

    @Test
    void checkStatus_withoutToken_returns401() throws Exception {
        Transaction tx = createTransaction(TERMINAL_ID, "TX-OWN");

        mockMvc.perform(get("/api/v1/transactions/{identifier}/status", tx.getId()))
                .andExpect(status().isUnauthorized());

        // Без входа статус не узнать и по номеру заказа провайдера.
        mockMvc.perform(get("/api/v1/transactions/{identifier}/status", tx.getProviderOrderId()))
                .andExpect(status().isUnauthorized());
    }

    // Чужой и несуществующий заказ отвечают одинаково, иначе перебором можно найти чужие заказы и терминалы.
    @Test
    void checkStatus_asForeignCompany_looksExactlyLikeAMissingOrder() throws Exception {
        Transaction tx = createTransaction(TERMINAL_ID, "TX-OWN");

        mockMvc.perform(authed(get("/api/v1/transactions/{identifier}/status", tx.getProviderOrderId()), foreignToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message", is("Transaction not found: " + tx.getProviderOrderId())));
        mockMvc.perform(authed(get("/api/v1/transactions/{identifier}/status", "ORD-NO-SUCH-ORDER"), foreignToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message", is("Transaction not found: ORD-NO-SUCH-ORDER")));

        verify(acquiringClient, never()).getOrderStatus(anyString(), anyString(), any());
    }

    @Test
    void checkStatus_asOwnCompany_returns200() throws Exception {
        Transaction tx = createTransaction(TERMINAL_ID, "TX-OWN");

        mockMvc.perform(authed(get("/api/v1/transactions/{identifier}/status", tx.getId()), headToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id", is(tx.getId().toString())))
                .andExpect(jsonPath("$.status", is("SUCCESS")));
    }

    // Мерчант видит причину отказа. PmoResultCode причиной здесь не считается.
    @Test
    void checkStatus_rejectedWithDeclineDescription_returnsFailureReason() throws Exception {
        Transaction pending = createTransaction(TERMINAL_ID, "TX-DECLINED", TransactionStatus.PENDING);
        doReturn(Map.of(
                "status", "Rejected",
                "custAttrs", List.of(
                        Map.of("rid", "PrevStatus", "valAsStr", "Preparing"),
                        Map.of("rid", "PmoResultCode", "valAsStr", "05"),
                        Map.of("rid", "DeclineDescription", "valAsStr", "Invalid PAN"),
                        Map.of("rid", "PmoDeclineDescription", "valAsStr", "Invalid cvv2 for this card."))))
                .when(acquiringClient).getOrderStatus(anyString(), anyString(), any());

        mockMvc.perform(authed(get("/api/v1/transactions/{identifier}/status", pending.getId()), headToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("FAILED")))
                .andExpect(jsonPath("$.failureReason", is("Invalid PAN")));

        Transaction failed = transactionRepository.findById(pending.getId()).orElseThrow();
        Assertions.assertEquals(TransactionStatus.FAILED, failed.getStatus());
        Assertions.assertEquals("Invalid PAN", failed.getProviderResponse().get("mpDeclineReason"));

        // Сохранённая причина отдаётся без нового запроса к эквайеру.
        mockMvc.perform(authed(get("/api/v1/transactions/{identifier}/status", pending.getId()), headToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.failureReason", is("Invalid PAN")));
    }

    // PmoResultCode: Approved у оплаченного платежа — не причина отказа.
    @Test
    void checkStatus_paidWithApprovedResultCode_hasNoFailureReason() throws Exception {
        Transaction pending = createTransaction(TERMINAL_ID, "TX-APPROVED", TransactionStatus.PENDING);
        doReturn(Map.of(
                "status", "FullyPaid",
                "custAttrs", List.of(
                        Map.of("rid", "PrevStatus", "valAsStr", "Preparing"),
                        Map.of("rid", "PmoResultCode", "valAsStr", "Approved"))))
                .when(acquiringClient).getOrderStatus(anyString(), anyString(), any());

        String body = mockMvc.perform(authed(get("/api/v1/transactions/{identifier}/status", pending.getId()), headToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("SUCCESS")))
                .andReturn().getResponse().getContentAsString();

        JsonNode failureReason = objectMapper.readTree(body).get("failureReason");
        Assertions.assertTrue(failureReason == null || failureReason.isNull(),
                "a paid transaction has no failure reason, got: " + failureReason);
    }

    // Карта, RRN и код авторизации лежат внутри заказа, а не на верхнем уровне ответа.
    @Test
    void checkStatus_fullPayload_returnsMaskedCardRrnAndApprovalCode() throws Exception {
        Transaction pending = createTransaction(TERMINAL_ID, "TX-CARD-FACTS", TransactionStatus.PENDING);
        doReturn(contractOrderPayload())
                .when(acquiringClient).getOrderStatus(anyString(), anyString(), any());

        mockMvc.perform(authed(get("/api/v1/transactions/{identifier}/status", pending.getId()), headToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("SUCCESS")))
                .andExpect(jsonPath("$.cardNumberMasked", is("426863******3689")))
                .andExpect(jsonPath("$.rrn", is("629677123123123123")))
                .andExpect(jsonPath("$.approvalCode", is("629677")));

        // Второе чтение берёт те же данные из базы, не спрашивая эквайера.
        mockMvc.perform(authed(get("/api/v1/transactions/{identifier}/status", pending.getId()), headToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cardNumberMasked", is("426863******3689")))
                .andExpect(jsonPath("$.rrn", is("629677123123123123")))
                .andExpect(jsonPath("$.approvalCode", is("629677")));
        verify(acquiringClient, times(1)).getOrderStatus(anyString(), anyString(), any());
    }

    // В списке и в карточке операции данные карты должны совпадать.
    @Test
    void listTransactions_showsTheSameCardFactsAsTheStatusCard() throws Exception {
        Transaction pending = createTransaction(TERMINAL_ID, "TX-CARD-FACTS-LIST", TransactionStatus.PENDING);
        doReturn(contractOrderPayload())
                .when(acquiringClient).getOrderStatus(anyString(), anyString(), any());

        String card = mockMvc.perform(authed(get("/api/v1/transactions/{identifier}/status", pending.getId()), headToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode fromCard = objectMapper.readTree(card);

        String list = mockMvc.perform(authed(get("/api/v1/transactions"), headToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(1)))
                .andExpect(jsonPath("$.content[0].id", is(pending.getId().toString())))
                .andExpect(jsonPath("$.content[0].cardNumberMasked", is("426863******3689")))
                .andExpect(jsonPath("$.content[0].rrn", is("629677123123123123")))
                .andExpect(jsonPath("$.content[0].approvalCode", is("629677")))
                .andReturn().getResponse().getContentAsString();
        JsonNode fromList = objectMapper.readTree(list).get("content").get(0);

        for (String field : List.of("cardNumberMasked", "rrn", "approvalCode")) {
            Assertions.assertEquals(fromCard.get(field), fromList.get(field),
                    field + " must be the same in the list and on the card");
        }
    }

    @Test
    void checkStatus_asSystemAdmin_returns200() throws Exception {
        Transaction tx = createTransaction(FOREIGN_TERMINAL_ID, "TX-FOREIGN");

        mockMvc.perform(authed(get("/api/v1/transactions/{identifier}/status", tx.getId()), adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id", is(tx.getId().toString())));
    }

    // --- Страница возврата плательщика ---

    @Test
    void redirectPage_forSuccessfulPayment_rendersReceipt() throws Exception {
        Transaction tx = createTransaction(TERMINAL_ID, "ORDER-RECEIPT", TransactionStatus.SUCCESS);

        mockMvc.perform(get("/api/v1/payment-links/redirect/{tx}", tx.getRidByMerchant()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Transaction Receipt")))
                .andExpect(content().string(containsString("100.00 AZN")))
                .andExpect(content().string(containsString("ORDER-RECEIPT")))
                // На странице не должно быть скриптов: сама она никуда не обращается.
                .andExpect(content().string(not(containsString("<script"))))
                .andExpect(content().string(not(containsString("/api/v1/transactions"))));
    }

    // На чеке все реквизиты по закону. Страница открыта всем: первых шести цифр карты, пароля заказа и внутреннего id
    // на ней нет.
    @Test
    void redirectPage_rendersTheLawfulReceiptRequisites() throws Exception {
        jdbcTemplate.update("UPDATE companies SET tax_id = '2000000002' WHERE id = 'test-company'");
        doReturn(contractOrderPayload())
                .when(acquiringClient).getOrderStatus(anyString(), anyString(), any());
        Transaction tx = createTransaction(TERMINAL_ID, "ORDER-LAWFUL", TransactionStatus.PENDING);
        PaymentLink link = paymentLinkRepository.findById(tx.getLink().getId()).orElseThrow();
        link.setCustomerName("Aysel Mammadova");
        link.setCustomerEmail("aysel@example.az");
        link.setCustomerPhone("+994501234567");
        paymentLinkRepository.save(link);

        String page = mockMvc.perform(get("/api/v1/payment-links/redirect/{tx}", tx.getRidByMerchant()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        for (String expected : List.of(
                "Ödəniş çeki", "Test Payment Provider LLC", "1700000001",
                "Company test-company", "2000000002", "Test Terminal", "TID-Admin",
                "ORD-ORDER-LAWFUL", "629677123123123123", "629677", "Visa", "**** 3689",
                "14.03.2023 10:30:39", "100.00 AZN", "RID-ORDER-LAWFUL", "ORDER-LAWFUL",
                "Fixture for ORDER-LAWFUL", "Aysel Mammadova", "aysel@example.az", "+994501234567")) {
            Assertions.assertTrue(page.contains(expected), "the receipt must show " + expected);
        }
        for (String leaked : List.of("426863", "1h1pq153fk8xk", "provider-password", tx.getId().toString())) {
            Assertions.assertFalse(page.contains(leaked), "the receipt must not show " + leaked);
        }
        Assertions.assertTrue(page.contains("name=\"referrer\" content=\"no-referrer\""));
    }

    // Если VÖEN продавца неизвестен, строки на чеке нет: выдумывать реквизит нельзя.
    @Test
    void redirectPage_companyWithoutTaxId_omitsOnlyTheMerchantTaxIdLine() throws Exception {
        Transaction tx = createTransaction(TERMINAL_ID, "ORDER-NO-VOEN", TransactionStatus.SUCCESS);

        String page = mockMvc.perform(get("/api/v1/payment-links/redirect/{tx}", tx.getRidByMerchant()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        Assertions.assertTrue(page.contains("Company test-company"));
        Assertions.assertTrue(page.contains("1700000001"));
        Assertions.assertEquals(1, page.split("VÖEN<span", -1).length - 1,
                "only the provider's VÖEN line is expected");
    }

    @Test
    void redirectPage_forPendingPayment_rendersPendingState() throws Exception {
        // Заказ ещё не оплачен: проверяем один раз и сообщаем об этом.
        doReturn(Map.of("status", "Preparing"))
                .when(acquiringClient).getOrderStatus(anyString(), anyString(), any());

        Transaction tx = createTransaction(TERMINAL_ID, "ORDER-PENDING", TransactionStatus.PENDING);

        mockMvc.perform(get("/api/v1/payment-links/redirect/{tx}", tx.getRidByMerchant()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("being processed")))
                .andExpect(content().string(not(containsString("Transaction Receipt"))))
                .andExpect(content().string(not(containsString("<script"))));

        Assertions.assertEquals(TransactionStatus.PENDING,
                transactionRepository.findById(tx.getId()).orElseThrow().getStatus());
    }

    @Test
    void redirectPage_withUnknownRidByMerchant_rendersNeutralPage() throws Exception {
        mockMvc.perform(get("/api/v1/payment-links/redirect/{tx}", UUID.randomUUID()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("unavailable")))
                .andExpect(content().string(not(containsString("Transaction Receipt"))));
    }

    @Test
    void redirectPage_withMalformedTx_rendersNeutralPage() throws Exception {
        mockMvc.perform(get("/api/v1/payment-links/redirect/{tx}", "not-a-uuid"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("unavailable")))
                .andExpect(content().string(not(containsString("Transaction Receipt"))));
    }

    @Test
    void redirectPage_ignoresProviderIdQueryParam() throws Exception {
        Transaction shown = createTransaction(TERMINAL_ID, "TX-ONE", TransactionStatus.SUCCESS);
        Transaction other = createTransaction(TERMINAL_ID, "TX-TWO", TransactionStatus.PENDING);

        // Параметры адреса может подделать кто угодно: выбирать по ним операцию или менять её статус нельзя.
        mockMvc.perform(get("/api/v1/payment-links/redirect/{tx}", shown.getRidByMerchant())
                        .param("ID", other.getProviderOrderId())
                        .param("PASSWORD", "provider-password")
                        .param("STATUS", "Declined"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("TX-ONE")))
                .andExpect(content().string(not(containsString("TX-TWO"))));

        Assertions.assertEquals(TransactionStatus.PENDING,
                transactionRepository.findById(other.getId()).orElseThrow().getStatus());
    }

    // --- Повторное открытие ссылки ---

    // Холд нельзя помечать неуспешным: деньги на карте остались бы заморожены, а списать их было бы нельзя.
    @Test
    void reopen_withAuthorizedTransaction_doesNotMarkItFailed() throws Exception {
        PaymentLink link = linkFixture(UsageType.MULTIPLE, 25);
        Transaction held = attemptFixture(link, TransactionStatus.AUTHORIZED);

        mockMvc.perform(post("/api/v1/payment-links/{id}/open", link.getId()))
                .andExpect(status().isSeeOther());

        Assertions.assertEquals(TransactionStatus.AUTHORIZED,
                transactionRepository.findById(held.getId()).orElseThrow().getStatus());
        // Новая попытка создаётся рядом с холдом, а не вместо него.
        Assertions.assertEquals(2, transactionRepository.findByLinkIdOrderByCreatedAtDesc(link.getId()).size());
    }

    // Холд занимает место единственного платежа: второе открытие дало бы вторую оплату.
    @Test
    void reopen_singleUseLink_withAuthorizedTransaction_isRefused() throws Exception {
        PaymentLink link = linkFixture(UsageType.SINGLE, null);
        Transaction held = attemptFixture(link, TransactionStatus.AUTHORIZED);
        // Перед отказом сервис спрашивает эквайера: холд ещё жив.
        doReturn(Map.of("id", 11338, "status", "Authorized"))
                .when(acquiringClient).getOrderStatus(anyString(), anyString(), any());

        mockMvc.perform(post("/api/v1/payment-links/{id}/open", link.getId()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message", is("Payment link has an authorized payment awaiting capture")));

        verify(acquiringClient, never()).createEcomOrder(any(), any(), any(), any(), anyString());
        Assertions.assertEquals(TransactionStatus.AUTHORIZED,
                transactionRepository.findById(held.getId()).orElseThrow().getStatus());
    }

    // Неоплаченную попытку не закрываем: её ещё могут оплатить. У многоразовой ссылки это другой плательщик.
    @Test
    void reopen_withUnpaidPendingTransaction_keepsItPendingAndProceeds() throws Exception {
        PaymentLink link = linkFixture(UsageType.MULTIPLE, 5);
        Transaction abandoned = attemptFixture(link, TransactionStatus.PENDING);
        doReturn(Map.of("id", 11338, "status", "Preparing"))
                .when(acquiringClient).getOrderStatus(anyString(), anyString(), any());

        mockMvc.perform(post("/api/v1/payment-links/{id}/open", link.getId()))
                .andExpect(status().isSeeOther());

        Assertions.assertEquals(TransactionStatus.PENDING,
                transactionRepository.findById(abandoned.getId()).orElseThrow().getStatus());

        List<Transaction> attempts = transactionRepository.findByLinkIdOrderByCreatedAtDesc(link.getId());
        Assertions.assertEquals(2, attempts.size());
        Assertions.assertEquals(TransactionStatus.PENDING, attempts.getFirst().getStatus());
    }

    // Пока первый заказ ещё можно оплатить, второй создавать нельзя: ссылку оплатят дважды.
    @Test
    void reopen_singleUseWithALiveSession_isRefusedAndOpensNoSecondOrder() throws Exception {
        PaymentLink link = linkFixture(UsageType.SINGLE, null);
        Transaction live = attemptFixture(link, TransactionStatus.PENDING);
        doReturn(Map.of("id", 11338, "status", "Preparing"))
                .when(acquiringClient).getOrderStatus(anyString(), anyString(), any());

        mockMvc.perform(post("/api/v1/payment-links/{id}/open", link.getId()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", is(
                        "A payment session for this link is already open; complete it or try again in about 10 minutes")));

        verify(acquiringClient, never()).createEcomOrder(any(), any(), any(), any(), anyString());
        Assertions.assertEquals(List.of(live.getId()), transactionRepository.findByLinkIdOrderByCreatedAtDesc(link.getId())
                .stream().map(Transaction::getId).toList());
        Assertions.assertEquals(TransactionStatus.PENDING,
                transactionRepository.findById(live.getId()).orElseThrow().getStatus());
    }

    // Браузер получает отказ страницей, остальные — JSON. Текста ошибки на странице нет.
    @Test
    void reopen_singleUseWithALiveSession_fromTheBrowser_isRefusedWithAPage() throws Exception {
        PaymentLink link = linkFixture(UsageType.SINGLE, null);
        attemptFixture(link, TransactionStatus.PENDING);
        doReturn(Map.of("id", 11338, "status", "Preparing"))
                .when(acquiringClient).getOrderStatus(anyString(), anyString(), any());

        mockMvc.perform(post("/api/v1/payment-links/{id}/open", link.getId()).header(HttpHeaders.ACCEPT, BROWSER_ACCEPT))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andExpect(content().string(containsString("A payment has already been started")))
                .andExpect(content().string(not(containsString("about 10 minutes"))));

        verify(acquiringClient, never()).createEcomOrder(any(), any(), any(), any(), anyString());
    }

    // У истёкшей ссылки и сбоя эквайера свои страницы, но статусы ответа прежние: 403 и 503.
    @Test
    void open_fromTheBrowser_refusalsAndFailuresArePages() throws Exception {
        PaymentLink expired = linkFixture(UsageType.SINGLE, null, Instant.now().minus(Duration.ofHours(1)));
        mockMvc.perform(post("/api/v1/payment-links/{id}/open", expired.getId()).header(HttpHeaders.ACCEPT, BROWSER_ACCEPT))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("This payment link is not available")));

        PaymentLink live = linkFixture(UsageType.MULTIPLE, 5);
        Mockito.doThrow(io.github.resilience4j.circuitbreaker.CallNotPermittedException.createCallNotPermittedException(
                        io.github.resilience4j.circuitbreaker.CircuitBreaker.ofDefaults("acquiring")))
                .when(acquiringClient).createEcomOrder(any(), any(), any(), any(), any());
        mockMvc.perform(post("/api/v1/payment-links/{id}/open", live.getId()).header(HttpHeaders.ACCEPT, BROWSER_ACCEPT))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().string(containsString("The payment could not be started")))
                .andExpect(content().string(not(containsString("nothing was sent"))));
    }

    // По другим адресам браузер тоже получает JSON.
    @Test
    void errorPage_isOnlyForTheLinkAddress() throws Exception {
        mockMvc.perform(get("/api/v1/transactions/not-a-uuid")
                        .header(HttpHeaders.AUTHORIZATION, headToken)
                        .header(HttpHeaders.ACCEPT, BROWSER_ACCEPT))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("Parameter 'id' has an invalid value")));
    }

    // Спрашивать нужно обо всех попытках: оплаченной может быть не последняя. Найденная оплата сохраняется и при
    // отказе.
    @Test
    void reopen_singleUse_anEarlierAttemptPaidAtTheAcquirer_refusesTheOpen() throws Exception {
        PaymentLink link = linkFixture(UsageType.SINGLE, null);
        Transaction paid = attemptFixture(link, TransactionStatus.PENDING);
        backdateAttempt(paid, Duration.ofMinutes(8));
        Transaction expired = attemptFixture(link, TransactionStatus.PENDING);
        Mockito.doAnswer(invocation -> paid.getProviderOrderId().equals(invocation.getArgument(0))
                        ? Map.of("id", 11338, "status", "FullyPaid")
                        : Map.of("id", 11339, "status", "Expired"))
                .when(acquiringClient).getOrderStatus(anyString(), anyString(), any());

        mockMvc.perform(post("/api/v1/payment-links/{id}/open", link.getId()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message", is("Single-use payment link has already been used")));

        verify(acquiringClient, never()).createEcomOrder(any(), any(), any(), any(), anyString());
        verify(acquiringClient).getOrderStatus(eq(paid.getProviderOrderId()), anyString(), any());
        verify(acquiringClient).getOrderStatus(eq(expired.getProviderOrderId()), anyString(), any());
        Assertions.assertEquals(TransactionStatus.SUCCESS,
                transactionRepository.findById(paid.getId()).orElseThrow().getStatus());
        Assertions.assertEquals(TransactionStatus.FAILED,
                transactionRepository.findById(expired.getId()).orElseThrow().getStatus());
    }

    // Эквайер не ответил о свежей попытке: её могли оплатить, поэтому второй заказ не создаём.
    @Test
    void reopen_singleUseWhoseRecentSessionCouldNotBeChecked_isRefused() throws Exception {
        PaymentLink link = linkFixture(UsageType.SINGLE, null);
        attemptFixture(link, TransactionStatus.PENDING);
        Mockito.doThrow(new org.springframework.web.client.ResourceAccessException("Read timed out"))
                .when(acquiringClient).getOrderStatus(anyString(), anyString(), any());

        mockMvc.perform(post("/api/v1/payment-links/{id}/open", link.getId()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", is(
                        "The previous payment session for this link could not be checked; try again in a minute")));

        verify(acquiringClient, never()).createEcomOrder(any(), any(), any(), any(), anyString());
    }

    // Попытку старше получаса оплатить уже нельзя, поэтому молчание эквайера о ней ссылку не блокирует.
    @Test
    void reopen_singleUseWhoseUncheckableSessionIsOlderThanAnOrderLives_proceeds() throws Exception {
        PaymentLink link = linkFixture(UsageType.SINGLE, null);
        Transaction stale = attemptFixture(link, TransactionStatus.PENDING);
        backdateAttempt(stale, Duration.ofMinutes(31));
        Mockito.doThrow(new org.springframework.web.client.ResourceAccessException("Read timed out"))
                .when(acquiringClient).getOrderStatus(anyString(), anyString(), any());

        mockMvc.perform(post("/api/v1/payment-links/{id}/open", link.getId()))
                .andExpect(status().isSeeOther());

        Assertions.assertEquals(2, transactionRepository.findByLinkIdOrderByCreatedAtDesc(link.getId()).size());
    }

    // Плательщик оплатил и открыл ссылку снова: второго заказа нет, а найденная оплата сохраняется и при отказе.
    @Test
    void reopen_withPendingTransactionPaidAtAcquirer_refusesSecondPayment() throws Exception {
        PaymentLink link = linkFixture(UsageType.SINGLE, null);
        Transaction paid = attemptFixture(link, TransactionStatus.PENDING);
        doReturn(Map.of("id", 11338, "status", "FullyPaid"))
                .when(acquiringClient).getOrderStatus(anyString(), anyString(), any());

        mockMvc.perform(post("/api/v1/payment-links/{id}/open", link.getId()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message", is("Single-use payment link has already been used")));

        verify(acquiringClient, never()).createEcomOrder(any(), any(), any(), any(), anyString());
        Assertions.assertEquals(TransactionStatus.SUCCESS,
                transactionRepository.findById(paid.getId()).orElseThrow().getStatus());
        Assertions.assertEquals(PaymentLinkStatus.COMPLETED,
                paymentLinkRepository.findById(link.getId()).orElseThrow().getStatus());
    }

    // Банк сам снял холд без списания: ссылку снова можно оплатить.
    @Test
    void reopen_singleUseLink_whoseHoldWasReleasedByTheBank_opensAgain() throws Exception {
        PaymentLink link = linkFixture(UsageType.SINGLE, null);
        Transaction held = attemptFixture(link, TransactionStatus.AUTHORIZED);
        doReturn(Map.of("id", 11338, "status", "Closed", "prevStatus", "Authorized",
                "trans", List.of(Map.of("clearAmount", 0, "billingStatus", "Normal"))))
                .when(acquiringClient).getOrderStatus(anyString(), anyString(), any());

        mockMvc.perform(post("/api/v1/payment-links/{id}/open", link.getId()))
                .andExpect(status().isSeeOther());

        Assertions.assertEquals(TransactionStatus.FAILED,
                transactionRepository.findById(held.getId()).orElseThrow().getStatus());
    }

    // Холд занимает место в лимите, как и оплата.
    @Test
    void multiUseLink_authorizedCountsTowardsLimit() throws Exception {
        PaymentLink link = linkFixture(UsageType.MULTIPLE, 1);
        attemptFixture(link, TransactionStatus.AUTHORIZED);
        doReturn(Map.of("id", 11338, "status", "Authorized"))
                .when(acquiringClient).getOrderStatus(anyString(), anyString(), any());

        mockMvc.perform(post("/api/v1/payment-links/{id}/open", link.getId()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message", is("Payment link has an authorized payment awaiting capture")));

        verify(acquiringClient, never()).createEcomOrder(any(), any(), any(), any(), anyString());
    }

    // --- Платёж считается один раз ---

    // Hibernate сохраняет новый статус перед подсчётом: лишняя единица закрыла бы ссылку раньше времени.
    @Test
    void refreshStatus_onMultiUseLink_doesNotCompleteAfterFirstPayment() throws Exception {
        UUID id = createMultiUseLinkAndGetId(2);

        settleOnePaymentThroughProvider(id);

        PaymentLink link = paymentLinkRepository.findById(id).orElseThrow();
        Assertions.assertEquals(PaymentLinkStatus.ACTIVE, link.getStatus());
        Assertions.assertEquals(1, link.getCurrentPaymentsCount());
    }

    @Test
    void refreshStatus_onMultiUseLink_completesAfterLastPayment() throws Exception {
        UUID id = createMultiUseLinkAndGetId(2);

        settleOnePaymentThroughProvider(id);
        settleOnePaymentThroughProvider(id);

        PaymentLink link = paymentLinkRepository.findById(id).orElseThrow();
        Assertions.assertEquals(PaymentLinkStatus.COMPLETED, link.getStatus());
        Assertions.assertEquals(2, link.getCurrentPaymentsCount());
    }

    // --- Срок жизни ссылки ---

    // Ссылка без срока не истекла бы никогда.
    @Test
    void createLink_withoutExpiresAt_getsDefaultTtl() throws Exception {
        Instant beforeCreate = Instant.now();

        Instant expiresAt = expiresAtOf(createLinkExpectingSuccess(validCreateRequest()));

        Instant expected = beforeCreate.plus(DEFAULT_TTL);
        Assertions.assertTrue(
                Duration.between(expected, expiresAt).abs().compareTo(Duration.ofSeconds(30)) < 0,
                "expected an expiry around " + expected + " but got " + expiresAt);
    }

    @Test
    void createLink_withExplicitExpiresAt_usesIt() throws Exception {
        Instant chosen = Instant.now().plus(Duration.ofDays(3)).truncatedTo(ChronoUnit.SECONDS);
        ObjectNode request = validCreateRequest();
        request.put("expiresAt", chosen.toString());

        var created = createLinkExpectingSuccess(request);

        Assertions.assertEquals(chosen, expiresAtOf(created));
        PaymentLink stored = paymentLinkRepository.findById(idOf(created)).orElseThrow();
        Assertions.assertEquals(chosen, stored.getExpiresAt());
    }

    @Test
    void createLink_withExpiresAtInThePast_returns400() throws Exception {
        ObjectNode request = validCreateRequest();
        request.put("expiresAt", Instant.now().minus(Duration.ofHours(1)).toString());

        mockMvc.perform(authed(post("/api/v1/payment-links"), headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("expiresAt must be in the future")));

        Assertions.assertTrue(paymentLinkRepository.findAll().isEmpty(), "the refused link must not be persisted");
    }

    // В отказе должен быть назван максимальный срок.
    @Test
    void createLink_withExpiresAtBeyondMaxTtl_returns400() throws Exception {
        ObjectNode request = validCreateRequest();
        request.put("expiresAt", Instant.now().plus(Duration.ofDays(100)).toString());

        mockMvc.perform(authed(post("/api/v1/payment-links"), headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("90 days")));

        Assertions.assertTrue(paymentLinkRepository.findAll().isEmpty(), "the refused link must not be persisted");
    }

    @Test
    void updateLink_withExpiresAtBeyondMaxTtl_returns400() throws Exception {
        UUID id = createLinkAndGetId(headToken);
        Instant before = paymentLinkRepository.findById(id).orElseThrow().getExpiresAt();

        ObjectNode update = objectMapper.createObjectNode();
        update.put("expiresAt", Instant.now().plus(Duration.ofDays(100)).toString());

        mockMvc.perform(authed(patch("/api/v1/payment-links/{id}", id), headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(update)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("90 days")));

        Assertions.assertEquals(before, paymentLinkRepository.findById(id).orElseThrow().getExpiresAt());
    }

    // Максимальный срок считается от создания ссылки: иначе её можно продлевать бесконечно.
    @Test
    void updateLink_onAnOldLink_cannotExtendBeyondMaxTtlFromCreation() throws Exception {
        UUID id = createLinkAndGetId(headToken);
        backdateCreatedAt(id, Duration.ofDays(80));

        ObjectNode tooFar = objectMapper.createObjectNode();
        tooFar.put("expiresAt", Instant.now().plus(Duration.ofDays(30)).toString());
        mockMvc.perform(authed(patch("/api/v1/payment-links/{id}", id), headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(tooFar)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("90 days")));

        // В пределах максимума старую ссылку продлить можно.
        Instant withinCeiling = Instant.now().plus(Duration.ofDays(5)).truncatedTo(ChronoUnit.SECONDS);
        ObjectNode allowed = objectMapper.createObjectNode();
        allowed.put("expiresAt", withinCeiling.toString());
        mockMvc.perform(authed(patch("/api/v1/payment-links/{id}", id), headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(allowed)))
                .andExpect(status().isOk());

        Assertions.assertEquals(withinCeiling, paymentLinkRepository.findById(id).orElseThrow().getExpiresAt());
    }

    @Test
    void updateLink_withValidExpiresAt_extendsIt() throws Exception {
        UUID id = createLinkAndGetId(headToken);
        Instant extended = Instant.now().plus(Duration.ofDays(10)).truncatedTo(ChronoUnit.SECONDS);

        ObjectNode update = objectMapper.createObjectNode();
        update.put("expiresAt", extended.toString());

        String response = mockMvc.perform(authed(patch("/api/v1/payment-links/{id}", id), headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(update)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        Assertions.assertEquals(extended, Instant.parse(objectMapper.readTree(response).get("expiresAt").asText()));
        Assertions.assertEquals(extended, paymentLinkRepository.findById(id).orElseThrow().getExpiresAt());
    }

    @Test
    void expiredLink_cannotBeOpened() throws Exception {
        PaymentLink link = linkFixture(UsageType.SINGLE, null, Instant.now().minus(Duration.ofMinutes(1)));

        mockMvc.perform(post("/api/v1/payment-links/{id}/open", link.getId()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message", is("Payment link has expired")));

        verify(acquiringClient, never()).createEcomOrder(any(), any(), any(), any(), anyString());
        // Ссылка истекает сразу при открытии, а не при следующем проходе планировщика.
        Assertions.assertEquals(PaymentLinkStatus.EXPIRED,
                paymentLinkRepository.findById(link.getId()).orElseThrow().getStatus());
    }

    @Test
    void scheduler_marksExpiredLinksAsExpired() {
        PaymentLink overdue = linkFixture(UsageType.SINGLE, null, Instant.now().minus(Duration.ofMinutes(1)));
        PaymentLink live = linkFixture(UsageType.SINGLE, null, Instant.now().plus(DEFAULT_TTL));

        // В тестах планировщик выключен, поэтому вызываем его сами, в транзакции.
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                new PaymentLinkScheduler(paymentLinkRepository, statusChangeAudit).cleanupExpiredLinksAndSessions());

        Assertions.assertEquals(PaymentLinkStatus.EXPIRED,
                paymentLinkRepository.findById(overdue.getId()).orElseThrow().getStatus());
        Assertions.assertEquals(PaymentLinkStatus.ACTIVE,
                paymentLinkRepository.findById(live.getId()).orElseThrow().getStatus());
    }

    // Каждая истёкшая ссылка — отдельная запись в журнале от имени system.
    @Test
    void expiredLinks_areJournaledOneByOne_bySystem() {
        PaymentLink overdue = linkFixture(UsageType.SINGLE, null, Instant.now().minus(Duration.ofMinutes(1)));
        PaymentLink live = linkFixture(UsageType.SINGLE, null, Instant.now().plus(DEFAULT_TTL));

        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                new PaymentLinkScheduler(paymentLinkRepository, statusChangeAudit).cleanupExpiredLinksAndSessions());

        List<Map<String, Object>> records = jdbcTemplate.queryForList(
                "SELECT performed_by, company_id, details, trace_id FROM audit_logs WHERE entity_type = 'PAYMENT_LINK' "
                        + "AND entity_id = ? AND action = 'STATUS_CHANGE'", overdue.getId().toString());
        Assertions.assertEquals(1, records.size(), records.toString());
        Assertions.assertEquals("system", records.getFirst().get("performed_by"));
        Assertions.assertEquals("test-company", records.getFirst().get("company_id"));
        Assertions.assertEquals("Status ACTIVE -> EXPIRED: the expiry time has passed", records.getFirst().get("details"));
        Assertions.assertTrue(String.valueOf(records.getFirst().get("trace_id")).startsWith("link-expiry-"),
                records.toString());
        Assertions.assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE entity_id = ?", Integer.class, live.getId().toString()));
    }

    // В журнале — тот, кто запросил статус. Повторная проверка без изменений записей не добавляет.
    @Test
    void aStatusChangeFromTheAcquirer_isJournaledUnderWhoeverAskedForIt() throws Exception {
        Transaction pending = createTransaction(TERMINAL_ID, "TX-JOURNAL", TransactionStatus.PENDING);
        doReturn(Map.of("status", "FullyPaid")).when(acquiringClient).getOrderStatus(anyString(), anyString(), any());

        mockMvc.perform(authed(get("/api/v1/transactions/{identifier}/status", pending.getId()), headToken)
                        .header("X-Trace-Id", "trace-status-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("SUCCESS")));
        mockMvc.perform(authed(get("/api/v1/transactions/{identifier}/status", pending.getId()), headToken))
                .andExpect(status().isOk());

        List<Map<String, Object>> records = jdbcTemplate.queryForList(
                "SELECT performed_by, company_id, details, trace_id FROM audit_logs WHERE entity_type = 'TRANSACTION' "
                        + "AND entity_id = ? AND action = 'STATUS_CHANGE'", pending.getId().toString());
        Assertions.assertEquals(1, records.size(), records.toString());
        Map<String, Object> record = records.getFirst();
        Assertions.assertEquals("head-user@test.com", record.get("performed_by"));
        Assertions.assertEquals("test-company", record.get("company_id"));
        Assertions.assertEquals("trace-status-1", record.get("trace_id"));
        Assertions.assertEquals("Status PENDING -> SUCCESS: acquirer reports \"FullyPaid\" (providerOrderId ORD-TX-JOURNAL)",
                record.get("details"));
        Assertions.assertEquals("Status ACTIVE -> COMPLETED: payment limit reached by transaction " + pending.getId(),
                jdbcTemplate.queryForObject("SELECT details FROM audit_logs WHERE entity_type = 'PAYMENT_LINK' "
                        + "AND entity_id = ? AND action = 'STATUS_CHANGE'", String.class, pending.getLink().getId().toString()));
    }

    // Ссылка, прочитанная до истечения, при сохранении не должна снова стать ACTIVE.
    @Test
    void aLinkReadBeforeItExpired_cannotBeSavedBackAsActive() {
        PaymentLink overdue = linkFixture(UsageType.SINGLE, null, Instant.now().minus(Duration.ofMinutes(1)));
        PaymentLink stale = paymentLinkRepository.findById(overdue.getId()).orElseThrow();

        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                new PaymentLinkScheduler(paymentLinkRepository, statusChangeAudit).cleanupExpiredLinksAndSessions());

        stale.setDescription("Edited from a copy read before the expiry");
        Assertions.assertThrows(OptimisticLockingFailureException.class, () -> paymentLinkRepository.save(stale));
        Assertions.assertEquals(PaymentLinkStatus.EXPIRED,
                paymentLinkRepository.findById(overdue.getId()).orElseThrow().getStatus());
    }

    // Задача по расписанию сработала бы посреди чужого теста: у каждой должен быть выключатель.
    @Test
    void noTaskRunsByTheClockInTests() {
        // Без этой проверки тест прошёл бы впустую.
        java.util.Collection<ScheduledTaskHolder> holders = applicationContext.getBeansOfType(ScheduledTaskHolder.class).values();
        org.junit.jupiter.api.Assertions.assertFalse(holders.isEmpty());
        List<String> tasks = holders.stream()
                .flatMap(holder -> holder.getScheduledTasks().stream())
                .map(String::valueOf)
                .toList();
        Assertions.assertTrue(tasks.isEmpty(), "scheduled in tests: " + tasks);
    }

    private JsonNode createLinkExpectingSuccess(ObjectNode request) throws Exception {
        String response = mockMvc.perform(authed(post("/api/v1/payment-links"), headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return objectMapper.readTree(response);
    }

    private static Instant expiresAtOf(JsonNode linkResponse) {
        return Instant.parse(linkResponse.get("expiresAt").asText());
    }

    private static UUID idOf(JsonNode linkResponse) {
        return UUID.fromString(linkResponse.get("id").asText());
    }

    // Обычный save не меняет created_at, поэтому отдельный запрос.
    private void backdateCreatedAt(UUID linkId, Duration age) {
        int rows = jdbcTemplate.update(
                "UPDATE payment_links SET created_at = TIMESTAMPADD(SECOND, ?, created_at) WHERE id = ?",
                -age.toSeconds(), linkId);
        Assertions.assertEquals(1, rows, "backdating helper must touch exactly one row");
    }

    private void backdateAttempt(Transaction attempt, Duration age) {
        int rows = jdbcTemplate.update(
                "UPDATE transactions SET created_at = TIMESTAMPADD(SECOND, ?, created_at) WHERE id = ?",
                -age.toSeconds(), attempt.getId());
        Assertions.assertEquals(1, rows, "backdating helper must touch exactly one row");
    }

    private void settleOnePaymentThroughProvider(UUID linkId) throws Exception {
        mockMvc.perform(post("/api/v1/payment-links/{id}/open", linkId))
                .andExpect(status().isSeeOther());

        Transaction attempt = transactionRepository.findByLinkIdOrderByCreatedAtDesc(linkId).getFirst();
        mockMvc.perform(authed(get("/api/v1/transactions/{identifier}/status", attempt.getProviderOrderId()), headToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("SUCCESS")));
    }

    private UUID createMultiUseLinkAndGetId(int maxPayments) throws Exception {
        ObjectNode request = validCreateRequest();
        request.put("merchantOrderId", "ORDER-MULTI-" + maxPayments);
        request.put("maxPayments", maxPayments);

        String response = mockMvc.perform(authed(post("/api/v1/payment-links"), headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return UUID.fromString(objectMapper.readTree(response).get("id").asText());
    }

    private PaymentLink linkFixture(UsageType usageType, Integer maxPayments) {
        return linkFixture(usageType, maxPayments, null);
    }

    private PaymentLink linkFixture(UsageType usageType, Integer maxPayments, Instant expiresAt) {
        return paymentLinkRepository.save(PaymentLink.builder()
                .expiresAt(expiresAt)
                .providerReference("RID-REOPEN")
                .merchantOrderId("ORDER-REOPEN")
                .terminalId(TERMINAL_ID)
                .amount(new BigDecimal("100.00"))
                .currency("AZN")
                .description("Reopen fixture")
                .paymentType(PaymentType.DMS)
                .usageType(usageType)
                .maxPayments(maxPayments)
                .currentPaymentsCount(0)
                .status(PaymentLinkStatus.ACTIVE)
                .build());
    }

    // Статус меняем после вставки: новая ссылка всегда создаётся ACTIVE.
    private PaymentLink linkFixtureInStatus(PaymentLinkStatus status, Instant expiresAt) {
        PaymentLink link = linkFixture(UsageType.MULTIPLE, 5, expiresAt);
        link.setStatus(status);
        return paymentLinkRepository.save(link);
    }

    private Transaction attemptFixture(PaymentLink link, TransactionStatus status) {
        return transactionRepository.save(Transaction.builder()
                .link(link)
                .ridByMerchant(UUID.randomUUID())
                .providerOrderId("ORD-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase())
                .providerPassword("provider-password")
                .amount(link.getAmount())
                .refundedAmount(BigDecimal.ZERO)
                .status(status)
                .build());
    }

    private Transaction createTransaction(int terminalId, String merchantOrderId) {
        return createTransaction(terminalId, merchantOrderId, TransactionStatus.SUCCESS);
    }

    private Transaction createTransaction(int terminalId, String merchantOrderId, TransactionStatus status) {
        PaymentLink link = paymentLinkRepository.save(PaymentLink.builder()
                .providerReference("RID-" + merchantOrderId)
                .merchantOrderId(merchantOrderId)
                .terminalId(terminalId)
                .amount(new BigDecimal("100.00"))
                .currency("AZN")
                .description("Fixture for " + merchantOrderId)
                .paymentType(PaymentType.SMS)
                .usageType(UsageType.SINGLE)
                .currentPaymentsCount(0)
                .status(PaymentLinkStatus.ACTIVE)
                .build());

        return transactionRepository.save(Transaction.builder()
                .link(link)
                .ridByMerchant(UUID.randomUUID())
                .providerOrderId("ORD-" + merchantOrderId)
                .providerPassword("provider-password")
                .amount(new BigDecimal("100.00"))
                .refundedAmount(BigDecimal.ZERO)
                .status(status)
                .build());
    }

    // Оплаченный заказ из контракта. Пароль оставлен намеренно: он есть и в настоящем ответе.
    private static Map<String, Object> contractOrderPayload() {
        Map<String, Object> purchase = new LinkedHashMap<>();
        purchase.put("approvalCode", "629677");
        purchase.put("actionId", "230314-06303941-0024iz=");
        purchase.put("orderId", 11338);
        purchase.put("terminalId", 1);
        purchase.put("merchantId", 1);
        purchase.put("billingStatus", "Normal");
        purchase.put("isReversal", false);
        purchase.put("ridByAcquirer", "230314000000002720");
        purchase.put("ridByPmo", "230314000000002720");
        purchase.put("regTime", "2023-03-14 10:30:39");
        purchase.put("clearDay", "2020-06-18");
        purchase.put("clearAmount", 5);
        purchase.put("clearCcy", "AZN");
        purchase.put("amount", 5);
        purchase.put("rrn", "629677123123123123");
        purchase.put("currency", "AZN");
        purchase.put("description", "Purchase");
        purchase.put("phase", "Single");
        purchase.put("type", "Purchase");

        Map<String, Object> srcToken = new LinkedHashMap<>();
        srcToken.put("id", 9216);
        srcToken.put("paymentMethod", "Card");
        srcToken.put("role", "Src");
        srcToken.put("status", "Active");
        srcToken.put("regTime", "2023-03-14 10:31:30");
        srcToken.put("entryMode", "ECommerce");
        srcToken.put("displayName", "426863******3689");
        srcToken.put("owner", Map.of());
        srcToken.put("card", Map.of(
                "authentication", Map.of("needCvv2", false, "needTds", false),
                "expiration", "0131",
                "brand", "Visa",
                "restoredFromId", 9217,
                "issuerRid", "4268"));

        Map<String, Object> order = new LinkedHashMap<>();
        order.put("id", 11338);
        order.put("hppUrl", "https://test.millikart.az:8004");
        order.put("password", "1h1pq153fk8xk");
        order.put("status", "FullyPaid");
        order.put("ridByMerchant", "123123871283618376123");
        order.put("prevStatus", "Preparing");
        order.put("lastStatusLogin", "Admin");
        order.put("amount", 5);
        order.put("currency", "AZN");
        order.put("createTime", "2023-03-14 10:31:23");
        order.put("storedTokens", List.of(Map.of("id", 9217)));
        order.put("trans", List.of(purchase));
        order.put("cvv2AuthStatus", "Provided");
        order.put("authorizedChargeAmount", 5);
        order.put("clearedChargeAmount", 5);
        order.put("clearedRefundAmount", 0);
        order.put("description", " test order");
        order.put("language", "en");
        order.put("srcToken", srcToken);
        order.put("custAttrs", List.of(
                Map.of("rid", "PrevStatus", "valAsStr", "Preparing"),
                Map.of("rid", "PmoResultCode", "valAsStr", "Approved")));
        return order;
    }

    private UUID createLinkAndGetId(String token) throws Exception {
        String response = mockMvc.perform(authed(post("/api/v1/payment-links"), token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validCreateRequest())))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return UUID.fromString(objectMapper.readTree(response).get("id").asText());
    }
}
