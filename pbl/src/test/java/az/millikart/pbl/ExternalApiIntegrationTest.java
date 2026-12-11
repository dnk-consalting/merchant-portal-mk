package az.millikart.pbl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import az.millikart.common.audit.AuditLog;
import az.millikart.common.audit.AuditOutcome;
import az.millikart.common.dto.PagedResponse;
import az.millikart.common.security.CredentialCipher;
import az.millikart.common.security.JwtProvider;
import az.millikart.common.security.UserPrincipal;
import az.millikart.pbl.domain.PaymentLink;
import az.millikart.pbl.domain.PaymentLinkStatus;
import az.millikart.pbl.domain.PaymentType;
import az.millikart.pbl.domain.Terminal;
import az.millikart.pbl.domain.Transaction;
import az.millikart.pbl.domain.TransactionStatus;
import az.millikart.pbl.domain.UsageType;
import az.millikart.pbl.dto.PaymentLinkSummaryResponse;
import az.millikart.pbl.provider.StubAcquirerConfig;
import az.millikart.pbl.repository.PaymentLinkRepository;
import az.millikart.pbl.repository.TerminalRepository;
import az.millikart.pbl.repository.TransactionRepository;
import az.millikart.pbl.service.PaymentLinkService;
import az.millikart.txpg.AcquirerDeclinedException;
import az.millikart.txpg.AcquirerUnreachableException;
import az.millikart.txpg.AcquiringClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

// Внешний API: клиент видит только созданные им ссылки, повтор создания по ключу не плодит ссылок, чужое отвечает
// как несуществующее, отозванный клиент теряет доступ сразу.
@SpringBootTest
@AutoConfigureMockMvc
@Import(StubAcquirerConfig.class)
class ExternalApiIntegrationTest {

    private static final String LINKS = "/api/ext/v1/payment-links";
    private static final String PAYMENTS = "/api/ext/v1/payments";
    private static final String KEY_HEADER = "Idempotency-Key";
    private static final String REPLAYED_HEADER = "Idempotent-Replayed";

    private static final int TERMINAL_ID = 123456789;
    private static final int SIBLING_TERMINAL_ID = 123456790;
    private static final int FOREIGN_TERMINAL_ID = 987654321;

    private static final UUID CLIENT = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000001");
    private static final String CLIENT_ID = "mpc_aaaaaaaaaaaaaaaa";
    private static final UUID NEIGHBOUR = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000002");
    private static final String NEIGHBOUR_ID = "mpc_bbbbbbbbbbbbbbbb";

    private static final List<String> LINK_FIELDS = List.of("amount", "createdAt", "currency", "currentPaymentsCount",
            "customer", "description", "expiresAt", "id", "lastPaidAt", "link", "maxPayments", "merchantOrderId",
            "metadata", "paymentType", "status", "terminal", "usageType");
    private static final List<String> PAYMENT_FIELDS = List.of("amount", "approvalCode", "capturedAmount", "cardLast4",
            "createdAt", "currency", "failureReason", "id", "paymentLinkId", "providerOrderId", "refundedAmount", "rrn",
            "status");

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private PaymentLinkRepository paymentLinkRepository;
    @Autowired private TransactionRepository transactionRepository;
    @Autowired private TerminalRepository terminalRepository;
    @Autowired private PaymentLinkService paymentLinkService;
    @Autowired private AuditLogTestRepository auditLogs;
    @Autowired private CredentialCipher credentialCipher;
    @Autowired private JdbcTemplate jdbcTemplate;
    // По умолчанию эквайер отвечает «оплачено», тест может задать свой ответ.
    @Autowired private AcquiringClient acquiringClient;

    private String clientToken;
    private String neighbourToken;

    @BeforeEach
    void setUp() {
        // Сам Mockito этот мок не сбрасывает: вызовы попали бы в проверки следующего теста.
        Mockito.reset(acquiringClient);
        transactionRepository.deleteAll();
        paymentLinkRepository.deleteAll();
        terminalRepository.deleteAll();
        ApiClientFixture.clean(jdbcTemplate);
        CompanyCredentialsFixture.seed(jdbcTemplate, credentialCipher, "test-company", "other-company");
        terminal(TERMINAL_ID, "test-company");
        terminal(SIBLING_TERMINAL_ID, "test-company");
        terminal(FOREIGN_TERMINAL_ID, "other-company");
        ApiClientFixture.active(jdbcTemplate, CLIENT, CLIENT_ID, "test-company", false, TERMINAL_ID);
        ApiClientFixture.active(jdbcTemplate, NEIGHBOUR, NEIGHBOUR_ID, "test-company", false,
                TERMINAL_ID, SIBLING_TERMINAL_ID);
        clientToken = token(CLIENT, CLIENT_ID);
        neighbourToken = token(NEIGHBOUR, NEIGHBOUR_ID);
        auditLogs.deleteAll();
    }

    @AfterEach
    void tearDown() {
        ApiClientFixture.clean(jdbcTemplate);
    }

    // --- Создание и ключ идемпотентности ---

    @Test
    void create_returnsTheWholeLink_andRecordsItsClient() throws Exception {
        MockHttpServletRequestBuilder request = created(clientToken, "key-1", smsLink("ORDER-1"));

        JsonNode link = bodyOf(mockMvc.perform(request)
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist(REPLAYED_HEADER))
                .andExpect(jsonPath("$.status", is("ACTIVE")))
                .andExpect(jsonPath("$.merchantOrderId", is("ORDER-1")))
                .andExpect(jsonPath("$.currentPaymentsCount", is(0)))
                // Пустые поля отдаются как null, а не пропускаются.
                .andExpect(jsonPath("$.customer", nullValue()))
                .andExpect(jsonPath("$.maxPayments", nullValue()))
                .andExpect(jsonPath("$.lastPaidAt", nullValue())));

        assertThat(fieldsOf(link)).isEqualTo(LINK_FIELDS);
        assertThat(link.get("link").asText()).endsWith("/api/v1/payment-links/" + link.get("id").asText() + "/open");
        PaymentLink stored = paymentLinkRepository.findById(UUID.fromString(link.get("id").asText())).orElseThrow();
        assertThat(stored.getApiClientId()).isEqualTo(CLIENT);
        assertThat(stored.getIdempotencyKey()).isEqualTo("key-1");
        assertThat(stored.getRequestHash()).hasSize(64);

        AuditLog record = single("CREATE");
        assertThat(record.getOutcome()).isEqualTo(AuditOutcome.SUCCESS);
        assertThat(record.getEntityType()).isEqualTo("PAYMENT_LINK");
        assertThat(record.getPerformedBy()).isEqualTo(CLIENT_ID);
        assertThat(record.getCompanyId()).isEqualTo("test-company");
    }

    // Повтор запроса после потерянного ответа не создаёт вторую ссылку и не пишет вторую запись в журнал.
    @Test
    void theSameKeyAndBody_returnTheSameLink_markedAsAReplay() throws Exception {
        String id = bodyOf(mockMvc.perform(created(clientToken, "key-1", smsLink("ORDER-1")))
                .andExpect(status().isCreated())).get("id").asText();

        mockMvc.perform(created(clientToken, "key-1", smsLink("ORDER-1")))
                .andExpect(status().isCreated())
                .andExpect(header().string(REPLAYED_HEADER, "true"))
                .andExpect(jsonPath("$.id", is(id)));

        assertThat(paymentLinkRepository.count()).isEqualTo(1);
        assertThat(single("CREATE").getEntityId()).isEqualTo(id);
    }

    // Сравниваются значения, а не текст: порядок полей, запись суммы и вид телефона повтор не ломают.
    @Test
    void aReplay_comparesValuesNotText() throws Exception {
        String first = "{\"terminal\": " + TERMINAL_ID + ", \"amount\": 100.50, \"currency\": \"AZN\", "
                + "\"paymentType\": \"SMS\", \"usageType\": \"SINGLE\", "
                + "\"customer\": {\"fullName\": \"John Doe\", \"phone\": \"+994 50 977 18 84\"}, "
                + "\"metadata\": {\"a\": 1, \"b\": {\"x\": true, \"y\": null}}}";
        String sameValues = "{\"metadata\": {\"b\": {\"y\": null, \"x\": true}, \"a\": 1}, "
                + "\"customer\": {\"phone\": \"0509771884\", \"fullName\": \"John Doe\", \"email\": null}, "
                + "\"usageType\": \"SINGLE\", \"paymentType\": \"SMS\", \"description\": null, "
                + "\"currency\": \"AZN\", \"amount\": 100.5, \"terminal\": " + TERMINAL_ID + "}";

        String id = bodyOf(mockMvc.perform(createdRaw(clientToken, "key-1", first))
                .andExpect(status().isCreated())).get("id").asText();
        mockMvc.perform(createdRaw(clientToken, "key-1", sameValues))
                .andExpect(status().isCreated())
                .andExpect(header().string(REPLAYED_HEADER, "true"))
                .andExpect(jsonPath("$.id", is(id)));

        assertThat(paymentLinkRepository.count()).isEqualTo(1);
    }

    // Ключ-константа иначе выдавал бы первую ссылку на каждый следующий заказ, с чужой суммой.
    @Test
    void theSameKey_withAnotherBody_isRefused() throws Exception {
        mockMvc.perform(created(clientToken, "key-1", smsLink("ORDER-1"))).andExpect(status().isCreated());
        ObjectNode otherAmount = smsLink("ORDER-1");
        otherAmount.put("amount", new BigDecimal("999.00"));

        mockMvc.perform(created(clientToken, "key-1", otherAmount))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code", is("IDEMPOTENCY_KEY_REUSED")));
        mockMvc.perform(created(clientToken, "key-1", smsLink("ORDER-2")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code", is("IDEMPOTENCY_KEY_REUSED")));

        assertThat(paymentLinkRepository.count()).isEqualTo(1);
    }

    // Ключ — свой у каждого клиента.
    @Test
    void twoClients_mayUseEqualKeys() throws Exception {
        String mine = bodyOf(mockMvc.perform(created(clientToken, "key-1", smsLink("ORDER-1")))
                .andExpect(status().isCreated())).get("id").asText();
        String theirs = bodyOf(mockMvc.perform(created(neighbourToken, "key-1", smsLink("ORDER-1")))
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist(REPLAYED_HEADER))).get("id").asText();

        assertThat(theirs).isNotEqualTo(mine);
        assertThat(paymentLinkRepository.count()).isEqualTo(2);
    }

    @Test
    void create_withoutAKey_isRefusedWithItsCode() throws Exception {
        MockHttpServletRequestBuilder withoutKey = post(LINKS)
                .header(HttpHeaders.AUTHORIZATION, clientToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(smsLink("ORDER-1").toString());

        mockMvc.perform(withoutKey)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code", is("IDEMPOTENCY_KEY_REQUIRED")));

        assertThat(paymentLinkRepository.count()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "with space", "with/slash", "кириллица",
            "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"})
    void create_withAMalformedKey_isRefused(String key) throws Exception {
        mockMvc.perform(created(clientToken, key, smsLink("ORDER-1")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code", is("IDEMPOTENCY_KEY_REQUIRED")));

        assertThat(paymentLinkRepository.count()).isZero();
    }

    // Терминал соседа по компании, чужой компании и несуществующий отвечают одинаково.
    @ParameterizedTest
    @ValueSource(ints = {SIBLING_TERMINAL_ID, FOREIGN_TERMINAL_ID, 555})
    void create_onATerminalOutsideTheClientList_isRefused(int terminalId) throws Exception {
        ObjectNode body = smsLink("ORDER-1");
        body.put("terminal", terminalId);

        mockMvc.perform(created(clientToken, "key-1", body))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code", is("TERMINAL_NOT_ALLOWED")))
                .andExpect(jsonPath("$.message", is("Access denied to terminal: " + terminalId)));

        assertThat(paymentLinkRepository.count()).isZero();
        AuditLog denied = single("READ");
        assertThat(denied.getOutcome()).isEqualTo(AuditOutcome.DENIED);
        assertThat(denied.getPerformedBy()).isEqualTo(CLIENT_ID);
        assertThat(denied.getCompanyId()).isEqualTo("test-company");
    }

    // Право на DMS читается из базы, а не из токена: снятое действует сразу, выданное — тоже.
    @Test
    void dms_followsTheClientRightInTheDatabase_notTheToken() throws Exception {
        ObjectNode dms = smsLink("ORDER-DMS");
        dms.put("paymentType", "DMS");
        String tokenClaimingDms = "Bearer " + jwtProvider.generateToken(
                CLIENT.toString(), CLIENT_ID, "API_CLIENT", "test-company", true);

        mockMvc.perform(created(tokenClaimingDms, "key-1", dms))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code", is("DMS_NOT_ALLOWED")));
        assertThat(paymentLinkRepository.count()).isZero();

        ApiClientFixture.allowDms(jdbcTemplate, CLIENT, true);
        mockMvc.perform(created(clientToken, "key-1", dms))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.paymentType", is("DMS")));
    }

    @Test
    void create_keepsTheRulesOfThePortal_andLimitsMetadata() throws Exception {
        ObjectNode negative = smsLink("ORDER-1");
        negative.put("amount", new BigDecimal("-1.00"));
        mockMvc.perform(created(clientToken, "key-1", negative))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("amount must be positive")));

        ObjectNode multipleWithCustomer = smsLink("ORDER-1");
        multipleWithCustomer.put("usageType", "MULTIPLE");
        multipleWithCustomer.put("maxPayments", 3);
        multipleWithCustomer.putObject("customer").put("fullName", "John Doe");
        mockMvc.perform(created(clientToken, "key-2", multipleWithCustomer))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("customer can only be set on a single-use link")));

        ObjectNode bigMetadata = smsLink("ORDER-1");
        bigMetadata.putObject("metadata").put("note", "x".repeat(4096));
        mockMvc.perform(created(clientToken, "key-3", bigMetadata))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("metadata must be at most 4096 bytes")));

        assertThat(paymentLinkRepository.count()).isZero();
    }

    // --- Чтение: только свои ссылки ---

    @Test
    void aClient_readsOnlyTheLinksItCreated() throws Exception {
        String mine = bodyOf(mockMvc.perform(created(clientToken, "key-1", smsLink("ORDER-1")))).get("id").asText();
        String neighbours = bodyOf(mockMvc.perform(created(neighbourToken, "key-1", smsLink("ORDER-2"))))
                .get("id").asText();
        UUID fromThePortal = portalLink(TERMINAL_ID).getId();
        auditLogs.deleteAll();

        JsonNode read = bodyOf(mockMvc.perform(get(LINKS + "/" + mine).header(HttpHeaders.AUTHORIZATION, clientToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id", is(mine))));
        assertThat(fieldsOf(read)).isEqualTo(LINK_FIELDS);

        // Ссылка соседа и ссылка, заведённая человеком на том же терминале, — как несуществующие.
        for (String foreign : List.of(neighbours, fromThePortal.toString())) {
            mockMvc.perform(get(LINKS + "/" + foreign).header(HttpHeaders.AUTHORIZATION, clientToken))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.message", is("Payment link not found: " + foreign)));
        }
        assertThat(auditLogs.findAll()).hasSize(2).allSatisfy(record -> {
            assertThat(record.getOutcome()).isEqualTo(AuditOutcome.DENIED);
            assertThat(record.getPerformedBy()).isEqualTo(CLIENT_ID);
        });

        // Несуществующий номер в журнал не идёт: случайными номерами его не засыпать.
        auditLogs.deleteAll();
        mockMvc.perform(get(LINKS + "/" + UUID.randomUUID()).header(HttpHeaders.AUTHORIZATION, clientToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(get(LINKS + "/not-a-uuid").header(HttpHeaders.AUTHORIZATION, clientToken))
                .andExpect(status().isBadRequest());
        assertThat(auditLogs.findAll()).isEmpty();
    }

    // Терминал сняли с клиента — его ссылки на этом терминале клиенту больше не видны, со следующего же запроса.
    @Test
    void aTerminalRemovedFromTheClient_hidesItsLinksAtOnce() throws Exception {
        String id = bodyOf(mockMvc.perform(created(neighbourToken, "key-1", smsLinkOn(SIBLING_TERMINAL_ID))))
                .get("id").asText();
        mockMvc.perform(get(LINKS + "/" + id).header(HttpHeaders.AUTHORIZATION, neighbourToken))
                .andExpect(status().isOk());

        ApiClientFixture.removeTerminal(jdbcTemplate, NEIGHBOUR, SIBLING_TERMINAL_ID);

        mockMvc.perform(get(LINKS + "/" + id).header(HttpHeaders.AUTHORIZATION, neighbourToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(post(LINKS + "/" + id + "/cancel").header(HttpHeaders.AUTHORIZATION, neighbourToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(get(LINKS).header(HttpHeaders.AUTHORIZATION, neighbourToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(0)));
        assertThat(paymentLinkRepository.findById(UUID.fromString(id)).orElseThrow().getStatus())
                .isEqualTo(PaymentLinkStatus.ACTIVE);
    }

    @Test
    void list_showsOnlyOwnLinks_newestFirst_withFilters() throws Exception {
        String older = bodyOf(mockMvc.perform(created(neighbourToken, "key-1", smsLink("ORDER-A")))).get("id").asText();
        String newer = bodyOf(mockMvc.perform(created(neighbourToken, "key-2", smsLinkOn(SIBLING_TERMINAL_ID))))
                .get("id").asText();
        mockMvc.perform(created(clientToken, "key-1", smsLink("ORDER-A"))).andExpect(status().isCreated());
        portalLink(TERMINAL_ID);
        backdate(UUID.fromString(older), Duration.ofHours(1));
        mockMvc.perform(post(LINKS + "/" + older + "/cancel").header(HttpHeaders.AUTHORIZATION, neighbourToken))
                .andExpect(status().isOk());

        JsonNode page = bodyOf(mockMvc.perform(get(LINKS).header(HttpHeaders.AUTHORIZATION, neighbourToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(2)))
                .andExpect(jsonPath("$.content[0].id", is(newer)))
                .andExpect(jsonPath("$.content[1].id", is(older))));
        // Строка списка — та же ссылка, что в одиночном чтении.
        assertThat(fieldsOf(page.get("content").get(0))).isEqualTo(LINK_FIELDS);

        mockMvc.perform(get(LINKS).param("status", "CANCELED").header(HttpHeaders.AUTHORIZATION, neighbourToken))
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.content[0].id", is(older)));
        mockMvc.perform(get(LINKS).param("terminal", String.valueOf(SIBLING_TERMINAL_ID))
                        .header(HttpHeaders.AUTHORIZATION, neighbourToken))
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.content[0].id", is(newer)));
        mockMvc.perform(get(LINKS).param("merchantOrderId", "ORDER-A").header(HttpHeaders.AUTHORIZATION, neighbourToken))
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.content[0].id", is(older)));
        mockMvc.perform(get(LINKS).param("merchantOrderId", "order-a").header(HttpHeaders.AUTHORIZATION, neighbourToken))
                .andExpect(jsonPath("$.content", hasSize(0)));
        // Терминал вне списка клиента сужает выборку до пустой, а не даёт отказ.
        mockMvc.perform(get(LINKS).param("terminal", String.valueOf(FOREIGN_TERMINAL_ID))
                        .header(HttpHeaders.AUTHORIZATION, neighbourToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(0)));
        mockMvc.perform(get(LINKS).param("size", "1").param("page", "-3").header(HttpHeaders.AUTHORIZATION, neighbourToken))
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.totalElements", is(2)))
                .andExpect(jsonPath("$.number", is(0)));
        mockMvc.perform(get(LINKS).param("status", "PAID").header(HttpHeaders.AUTHORIZATION, neighbourToken))
                .andExpect(status().isBadRequest());
    }

    // --- Отмена ---

    @Test
    void cancel_stopsTheLink_andRepeatingItWritesNothing() throws Exception {
        String id = bodyOf(mockMvc.perform(created(clientToken, "key-1", smsLink("ORDER-1")))).get("id").asText();
        auditLogs.deleteAll();

        mockMvc.perform(post(LINKS + "/" + id + "/cancel").header(HttpHeaders.AUTHORIZATION, clientToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("CANCELED")));
        AuditLog record = single("CANCEL");
        assertThat(record.getPerformedBy()).isEqualTo(CLIENT_ID);
        assertThat(record.getEntityId()).isEqualTo(id);

        mockMvc.perform(post(LINKS + "/" + id + "/cancel").header(HttpHeaders.AUTHORIZATION, clientToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("CANCELED")));
        assertThat(auditLogs.findAll()).hasSize(1);
    }

    // Оплаченную ссылку не отменить: мерчант должен узнать, что платёж состоялся.
    @Test
    void cancel_refusesAPaidOrSuspendedLink_andAcceptsAnExpiredOne() throws Exception {
        PaymentLink paid = ownLink(PaymentLinkStatus.COMPLETED);
        PaymentLink suspended = ownLink(PaymentLinkStatus.SUSPENDED);
        PaymentLink expired = ownLink(PaymentLinkStatus.EXPIRED);

        for (PaymentLink link : List.of(paid, suspended)) {
            mockMvc.perform(post(LINKS + "/" + link.getId() + "/cancel").header(HttpHeaders.AUTHORIZATION, clientToken))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code", is("LINK_NOT_CANCELABLE")));
            assertThat(paymentLinkRepository.findById(link.getId()).orElseThrow().getStatus())
                    .isEqualTo(link.getStatus());
        }
        mockMvc.perform(post(LINKS + "/" + expired.getId() + "/cancel").header(HttpHeaders.AUTHORIZATION, clientToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("CANCELED")));
    }

    @Test
    void cancel_ofSomeoneElsesLink_is404_andChangesNothing() throws Exception {
        UUID fromThePortal = portalLink(TERMINAL_ID).getId();

        mockMvc.perform(post(LINKS + "/" + fromThePortal + "/cancel").header(HttpHeaders.AUTHORIZATION, clientToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(post(LINKS + "/" + UUID.randomUUID() + "/cancel").header(HttpHeaders.AUTHORIZATION, clientToken))
                .andExpect(status().isNotFound());

        assertThat(paymentLinkRepository.findById(fromThePortal).orElseThrow().getStatus())
                .isEqualTo(PaymentLinkStatus.ACTIVE);
    }

    // --- Оплаты ---

    // От карты наружу — только последние 4 цифры; адреса и браузера плательщика в ответе нет.
    @Test
    void payments_arePaged_filteredByStatus_andCarryNoPayerData() throws Exception {
        PaymentLink link = ownLink(PaymentLinkStatus.ACTIVE);
        Transaction paid = attempt(link, TransactionStatus.SUCCESS);
        paid.setProviderResponse(Map.of("srcToken", Map.of("displayName", "426863******3689")));
        paid.setClientIp("203.0.113.7");
        paid.setUserAgent("Mozilla/5.0");
        transactionRepository.save(paid);
        attempt(link, TransactionStatus.FAILED);

        String body = mockMvc.perform(get(LINKS + "/" + link.getId() + "/payments")
                        .param("status", "SUCCESS").header(HttpHeaders.AUTHORIZATION, clientToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.content[0].id", is(paid.getId().toString())))
                .andExpect(jsonPath("$.content[0].paymentLinkId", is(link.getId().toString())))
                .andExpect(jsonPath("$.content[0].cardLast4", is("3689")))
                .andReturn().getResponse().getContentAsString();
        JsonNode payment = objectMapper.readTree(body).get("content").get(0);
        assertThat(fieldsOf(payment)).isEqualTo(PAYMENT_FIELDS);
        assertThat(payment.get("refundedAmount").decimalValue()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(body).doesNotContain("426863", "203.0.113.7", "Mozilla");

        mockMvc.perform(get(LINKS + "/" + link.getId() + "/payments").header(HttpHeaders.AUTHORIZATION, clientToken))
                .andExpect(jsonPath("$.totalElements", is(2)));
        mockMvc.perform(get(LINKS + "/" + link.getId() + "/payments").param("size", "1")
                        .header(HttpHeaders.AUTHORIZATION, clientToken))
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.totalPages", is(2)));
        mockMvc.perform(get(LINKS + "/" + link.getId() + "/payments").param("status", "PAID")
                        .header(HttpHeaders.AUTHORIZATION, clientToken))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get(LINKS + "/" + link.getId() + "/payments").header(HttpHeaders.AUTHORIZATION, neighbourToken))
                .andExpect(status().isNotFound());
    }

    // Эквайер отвечает «оплачено»: оплата становится SUCCESS, одноразовая ссылка — COMPLETED.
    @Test
    void refresh_asksTheAcquirerOnce_andTheLinkFollows() throws Exception {
        PaymentLink link = ownLink(PaymentLinkStatus.ACTIVE);
        Transaction pending = attempt(link, TransactionStatus.PENDING);

        JsonNode payment = bodyOf(mockMvc.perform(post(PAYMENTS + "/" + pending.getId() + "/refresh")
                        .header(HttpHeaders.AUTHORIZATION, clientToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("SUCCESS"))));
        assertThat(fieldsOf(payment)).isEqualTo(PAYMENT_FIELDS);

        mockMvc.perform(get(LINKS + "/" + link.getId()).header(HttpHeaders.AUTHORIZATION, clientToken))
                .andExpect(jsonPath("$.status", is("COMPLETED")))
                .andExpect(jsonPath("$.currentPaymentsCount", is(1)));

        // Оплату в конечном статусе эквайера не спрашивают.
        Mockito.clearInvocations(acquiringClient);
        mockMvc.perform(post(PAYMENTS + "/" + pending.getId() + "/refresh").header(HttpHeaders.AUTHORIZATION, clientToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("SUCCESS")));
        verify(acquiringClient, never()).getOrderStatus(anyString(), anyString(), any());
    }

    // Молчание эквайера — 503, а не 400 портала: программа прочла бы 400 как свою ошибку. Оплата не меняется.
    @Test
    void refresh_whenTheAcquirerGivesNoAnswer_is503_andThePaymentStays() throws Exception {
        PaymentLink link = ownLink(PaymentLinkStatus.ACTIVE);
        Transaction pending = attempt(link, TransactionStatus.PENDING);
        List<RuntimeException> failures = new ArrayList<>();
        failures.add(new AcquirerUnreachableException("Order status check failed: Read timed out"));
        failures.add(new AcquirerDeclinedException("Acquirer error: InvalidLogin"));
        failures.add(CallNotPermittedException.createCallNotPermittedException(CircuitBreaker.ofDefaults("acquiring")));

        for (RuntimeException failure : failures) {
            doThrow(failure).when(acquiringClient).getOrderStatus(anyString(), anyString(), any());

            mockMvc.perform(post(PAYMENTS + "/" + pending.getId() + "/refresh")
                            .header(HttpHeaders.AUTHORIZATION, clientToken))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code", is("ACQUIRER_UNAVAILABLE")));
            assertThat(transactionRepository.findById(pending.getId()).orElseThrow().getStatus())
                    .as(failure.getClass().getSimpleName()).isEqualTo(TransactionStatus.PENDING);
        }
    }

    @Test
    void refresh_ofSomeoneElsesPayment_is404_andTheAcquirerIsNotAsked() throws Exception {
        Transaction foreign = attempt(portalLink(TERMINAL_ID), TransactionStatus.PENDING);

        mockMvc.perform(post(PAYMENTS + "/" + foreign.getId() + "/refresh").header(HttpHeaders.AUTHORIZATION, clientToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message", is("Payment not found: " + foreign.getId())));
        mockMvc.perform(post(PAYMENTS + "/" + UUID.randomUUID() + "/refresh").header(HttpHeaders.AUTHORIZATION, clientToken))
                .andExpect(status().isNotFound());

        verify(acquiringClient, never()).getOrderStatus(anyString(), anyString(), any());
        assertThat(transactionRepository.findById(foreign.getId()).orElseThrow().getStatus())
                .isEqualTo(TransactionStatus.PENDING);
    }

    // --- Отзыв и граница ---

    // Токен отозванного клиента живёт ещё до 15 минут, но не действует: клиент читается из базы на каждом вызове.
    @Test
    void aRevokedClient_losesAccessAtOnce_thoughItsTokenIsStillValid() throws Exception {
        String id = bodyOf(mockMvc.perform(created(clientToken, "key-1", smsLink("ORDER-1")))).get("id").asText();
        Transaction pending = attempt(paymentLinkRepository.findById(UUID.fromString(id)).orElseThrow(),
                TransactionStatus.PENDING);

        ApiClientFixture.revoke(jdbcTemplate, CLIENT);

        mockMvc.perform(created(clientToken, "key-2", smsLink("ORDER-2"))).andExpect(status().isUnauthorized());
        // Повтор уже принятого запроса отозванному клиенту тоже не отвечает ссылкой.
        mockMvc.perform(created(clientToken, "key-1", smsLink("ORDER-1"))).andExpect(status().isUnauthorized());
        mockMvc.perform(get(LINKS + "/" + id).header(HttpHeaders.AUTHORIZATION, clientToken))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get(LINKS).header(HttpHeaders.AUTHORIZATION, clientToken)).andExpect(status().isUnauthorized());
        mockMvc.perform(post(LINKS + "/" + id + "/cancel").header(HttpHeaders.AUTHORIZATION, clientToken))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get(LINKS + "/" + id + "/payments").header(HttpHeaders.AUTHORIZATION, clientToken))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post(PAYMENTS + "/" + pending.getId() + "/refresh").header(HttpHeaders.AUTHORIZATION, clientToken))
                .andExpect(status().isUnauthorized());

        assertThat(paymentLinkRepository.count()).isEqualTo(1);
        assertThat(paymentLinkRepository.findById(UUID.fromString(id)).orElseThrow().getStatus())
                .isEqualTo(PaymentLinkStatus.ACTIVE);
        verify(acquiringClient, never()).getOrderStatus(anyString(), anyString(), any());
    }

    // Токен пользователя на внешний API не проходит, токен клиента — на API портала.
    @Test
    void theBoundary_holdsInBothDirections() throws Exception {
        String head = "Bearer " + jwtProvider.generateToken("head-user", "head@test.com", "COMPANY_HEAD", "test-company");
        String admin = "Bearer " + jwtProvider.generateToken("admin-user", "admin@test.com", "SYSTEM_ADMIN", null);

        for (String user : List.of(head, admin)) {
            mockMvc.perform(get(LINKS).header(HttpHeaders.AUTHORIZATION, user)).andExpect(status().isForbidden());
            mockMvc.perform(created(user, "key-1", smsLink("ORDER-1"))).andExpect(status().isForbidden());
        }
        mockMvc.perform(get(LINKS)).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/payment-links").header(HttpHeaders.AUTHORIZATION, clientToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/transactions").header(HttpHeaders.AUTHORIZATION, clientToken))
                .andExpect(status().isForbidden());

        assertThat(paymentLinkRepository.count()).isZero();
    }

    // Граница пути — не единственная защита: внутри сервиса клиент видит только свои терминалы, отозванный — ничего.
    @Test
    void insideTheService_aClientIsNarrowedToItsTerminals() {
        portalLink(TERMINAL_ID);
        portalLink(SIBLING_TERMINAL_ID);
        UserPrincipal client = new UserPrincipal(CLIENT.toString(), CLIENT_ID, "API_CLIENT", "test-company");

        PagedResponse<PaymentLinkSummaryResponse> visible =
                paymentLinkService.list(null, null, PageRequest.of(0, 20), client);
        assertThat(visible.content()).extracting(PaymentLinkSummaryResponse::terminal).containsExactly(TERMINAL_ID);

        ApiClientFixture.revoke(jdbcTemplate, CLIENT);
        assertThat(paymentLinkService.list(null, null, PageRequest.of(0, 20), client).content()).isEmpty();
    }

    // --- Помощники ---

    private void terminal(int id, String companyId) {
        terminalRepository.save(Terminal.builder()
                .id(id)
                .name("Terminal " + id)
                .login("TerminalSys/" + id).terminalRid("TID-" + id)
                .companyId(companyId)
                .build());
    }

    private String token(UUID id, String clientId) {
        return "Bearer " + jwtProvider.generateToken(id.toString(), clientId, "API_CLIENT", "test-company", false);
    }

    private ObjectNode smsLink(String merchantOrderId) {
        ObjectNode request = smsLinkOn(TERMINAL_ID);
        request.put("merchantOrderId", merchantOrderId);
        return request;
    }

    private ObjectNode smsLinkOn(int terminalId) {
        ObjectNode request = objectMapper.createObjectNode();
        request.put("terminal", terminalId);
        request.put("amount", new BigDecimal("100.50"));
        request.put("currency", "AZN");
        request.put("paymentType", "SMS");
        request.put("usageType", "SINGLE");
        return request;
    }

    private MockHttpServletRequestBuilder created(String token, String key, ObjectNode body) {
        return createdRaw(token, key, body.toString());
    }

    private MockHttpServletRequestBuilder createdRaw(String token, String key, String body) {
        return post(LINKS)
                .header(HttpHeaders.AUTHORIZATION, token)
                .header(KEY_HEADER, key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
    }

    private JsonNode bodyOf(ResultActions result) throws Exception {
        return objectMapper.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private static List<String> fieldsOf(JsonNode object) {
        List<String> names = new ArrayList<>();
        object.fieldNames().forEachRemaining(names::add);
        return names.stream().sorted().toList();
    }

    // Ссылка, заведённая человеком в портале: клиента у неё нет.
    private PaymentLink portalLink(int terminalId) {
        return paymentLinkRepository.save(linkOn(terminalId).build());
    }

    // Ссылка клиента в нужном статусе: новая всегда ACTIVE, поэтому статус ставим прямо в строке.
    private PaymentLink ownLink(PaymentLinkStatus status) {
        return paymentLinkRepository.save(linkOn(TERMINAL_ID)
                .apiClientId(CLIENT)
                .idempotencyKey("fixture-" + UUID.randomUUID())
                .requestHash("0".repeat(64))
                .status(status)
                .build());
    }

    private static PaymentLink.PaymentLinkBuilder linkOn(int terminalId) {
        return PaymentLink.builder()
                .providerReference("RID-FIXTURE")
                .merchantOrderId("ORDER-FIXTURE")
                .terminalId(terminalId)
                .amount(new BigDecimal("100.00"))
                .currency("AZN")
                .paymentType(PaymentType.SMS)
                .usageType(UsageType.SINGLE)
                .currentPaymentsCount(0)
                .status(PaymentLinkStatus.ACTIVE)
                .expiresAt(Instant.now().plus(Duration.ofHours(24)));
    }

    private Transaction attempt(PaymentLink link, TransactionStatus status) {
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

    // Время создания в UTC: мимо Hibernate его кодировал бы пояс JVM.
    private void backdate(UUID linkId, Duration age) {
        jdbcTemplate.update("UPDATE payment_links SET created_at = ? WHERE id = ?",
                java.time.LocalDateTime.ofInstant(Instant.now().minus(age), java.time.ZoneOffset.UTC), linkId);
    }

    private AuditLog single(String action) {
        List<AuditLog> records = auditLogs.findAll().stream()
                .filter(record -> action.equals(record.getAction()))
                .toList();
        assertThat(records).as("journal records with action " + action).hasSize(1);
        return records.getFirst();
    }
}
