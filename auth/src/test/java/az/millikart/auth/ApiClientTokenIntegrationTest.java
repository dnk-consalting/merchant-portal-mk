package az.millikart.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import az.millikart.auth.domain.Company;
import az.millikart.auth.dto.ApiTokenRequest;
import az.millikart.auth.dto.CreateApiClientRequest;
import az.millikart.auth.repository.CompanyRepository;
import az.millikart.auth.repository.UserRepository;
import az.millikart.common.audit.AuditLog;
import az.millikart.common.audit.AuditOutcome;
import az.millikart.common.security.JwtProvider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Claims;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

// Клиент внешнего API меняет clientId и секрет на токен; отказ один на все причины, секрет в журнал не попадает.
@SpringBootTest
@AutoConfigureMockMvc
class ApiClientTokenIntegrationTest {

    private static final String TOKEN = "/api/v1/auth/token";
    private static final String CLIENTS = "/api/v1/api-clients";

    // То же значение, что auth.login.rate-limit.max-failures.
    private static final int MAX_FAILURES_PER_ADDRESS = 10;

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private CompanyRepository companyRepository;
    @Autowired private AuditLogTestRepository auditLogs;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private DataSource dataSource;

    private String adminToken;
    private String id;
    private String clientId;
    private String secret;

    @BeforeEach
    void setUp() throws Exception {
        TerminalFixture.ensureSchema(dataSource);
        ApiClientFixture.clean(jdbcTemplate);
        TerminalFixture.clean(jdbcTemplate);
        userRepository.deleteAll();
        companyRepository.deleteAll();
        companyRepository.save(Company.builder().id("comp-01").name("MilliKart LLC").status("ACTIVE").build());
        int terminal = TerminalFixture.terminalOf(jdbcTemplate, "comp-01");
        adminToken = "Bearer " + jwtProvider.generateToken(
                UUID.randomUUID().toString(), "admin@millikart.az", "SYSTEM_ADMIN", null);

        JsonNode issued = issue("Shop backend", List.of(terminal), null);
        id = issued.get("client").get("id").asText();
        clientId = issued.get("client").get("clientId").asText();
        secret = issued.get("clientSecret").asText();
        auditLogs.deleteAll();
    }

    // Другие тесты чистят компании, а на них ссылается клиент: строки за собой убираем.
    @AfterEach
    void tearDown() {
        ApiClientFixture.clean(jdbcTemplate);
        TerminalFixture.clean(jdbcTemplate);
    }

    // Токен — обычный access-токен: логин в нём clientId, роль API_CLIENT. Выдача в журнал не пишется.
    @Test
    void theRightSecret_givesAnAccessTokenOfTheClient() throws Exception {
        JsonNode body = bodyOf(token(clientId, secret, "10.70.0.1")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tokenType", is("Bearer")))
                .andExpect(jsonPath("$.expiresIn", is((int) (jwtProvider.getExpirationMs() / 1000)))));

        Claims claims = jwtProvider.validateAndGetClaims(body.get("token").asText());
        assertThat(claims.getSubject()).isEqualTo(clientId);
        assertThat(claims.get("role")).isEqualTo("API_CLIENT");
        assertThat(claims.get("companyId")).isEqualTo("comp-01");
        assertThat(claims.get("userId")).isEqualTo(id);
        assertThat(claims.get(JwtProvider.DMS_LINKS_CLAIM)).isEqualTo(false);
        assertThat(body.has("refreshToken")).isFalse();
        assertThat(auditLogs.findAll()).isEmpty();
    }

    // Право на DMS-ссылки попадает в токен только у клиента, которому его включили.
    @Test
    void theDmsRight_isInTheTokenOnlyWhenTheClientHasIt() throws Exception {
        JsonNode withDms = issue("DMS shop", terminalsOfClient(), true);

        JsonNode body = bodyOf(token(withDms.get("client").get("clientId").asText(),
                withDms.get("clientSecret").asText(), "10.70.0.2").andExpect(status().isOk()));

        assertThat(jwtProvider.validateAndGetClaims(body.get("token").asText()).get(JwtProvider.DMS_LINKS_CLAIM))
                .isEqualTo(true);
    }

    // Незнакомый клиент, неверный секрет и отозванный клиент отвечают одинаково; причина — только в журнале.
    @Test
    void everyRefusal_isTheSame401_andTheJournalNamesTheReasonWithoutTheSecret() throws Exception {
        token("mpc_0000000000000000", secret, "10.70.0.3").andExpect(invalidClient());
        token(clientId, "not-the-secret", "10.70.0.3").andExpect(invalidClient());
        // Регистр секрета значим.
        token(clientId, secret.toLowerCase().equals(secret) ? secret.toUpperCase() : secret.toLowerCase(), "10.70.0.3")
                .andExpect(invalidClient());
        revoke();
        auditLogs.deleteAll();
        token(clientId, secret, "10.70.0.3").andExpect(invalidClient());

        AuditLog revoked = single("LOGIN");
        assertThat(revoked.getOutcome()).isEqualTo(AuditOutcome.DENIED);
        assertThat(revoked.getEntityType()).isEqualTo("AUTH");
        assertThat(revoked.getEntityId()).isEqualTo(clientId);
        assertThat(revoked.getPerformedBy()).isEqualTo(clientId);
        assertThat(revoked.getCompanyId()).isEqualTo("comp-01");
        assertThat(revoked.getDetails()).isEqualTo("Token refused: client is REVOKED");
        assertThat(revoked.getClientIp()).isEqualTo("10.70.0.3");
    }

    @Test
    void aRefusal_recordsTheReason_andNeverTheSecret() throws Exception {
        token("mpc_0000000000000000", "leaked-secret-value", "10.70.0.4").andExpect(invalidClient());
        token(clientId, "leaked-secret-value", "10.70.0.4").andExpect(invalidClient());

        List<AuditLog> records = auditLogs.findAll();
        assertThat(records).extracting(AuditLog::getDetails)
                .containsExactlyInAnyOrder("Token refused: unknown client", "Token refused: wrong secret");
        assertThat(records).allSatisfy(record -> {
            assertThat(record.getOutcome()).isEqualTo(AuditOutcome.DENIED);
            assertThat(record.getDetails()).doesNotContain("leaked-secret-value");
            assertThat(record.getEntityId()).doesNotContain("leaked-secret-value");
        });
        // Незнакомый клиент — без компании, свой — с ней.
        assertThat(records).extracting(AuditLog::getCompanyId).containsExactlyInAnyOrder(null, "comp-01");
    }

    @Test
    void theBody_isValidated() throws Exception {
        raw("{\"clientSecret\": \"x\"}", "10.70.0.5")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("clientId is required")));
        raw("{\"clientId\": \"mpc_0000000000000000\"}", "10.70.0.5")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("clientSecret is required")));
        token("x".repeat(65), secret, "10.70.0.5")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("clientId must be at most 64 characters")));
        token(clientId, "x".repeat(257), "10.70.0.5")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("clientSecret must be at most 256 characters")));

        assertThat(auditLogs.findAll()).isEmpty();
    }

    // clientId не секрет: если бы неверный секрет блокировал клиента, чужую интеграцию остановил бы кто угодно.
    @Test
    void wrongSecrets_doNotLockTheClient() throws Exception {
        for (int i = 0; i < MAX_FAILURES_PER_ADDRESS * 2; i++) {
            // С разных адресов, чтобы не сработал лимит адреса.
            token(clientId, "not-the-secret", "10.71.0." + (i + 1)).andExpect(invalidClient());
        }

        token(clientId, secret, "10.71.1.1").andExpect(status().isOk());
    }

    // Лимит адреса общий со входом: после десяти отказов адрес не получает токен и с верным секретом.
    @Test
    void anAddress_isLimitedAfterTenRefusals_andTheJournalGetsOneRecord() throws Exception {
        for (int i = 0; i < MAX_FAILURES_PER_ADDRESS; i++) {
            token(clientId, "not-the-secret", "10.72.0.1").andExpect(invalidClient());
        }

        token(clientId, secret, "10.72.0.1")
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code", is("TOO_MANY_ATTEMPTS")))
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER));
        // Другой адрес не задет.
        token(clientId, secret, "10.72.0.2").andExpect(status().isOk());

        assertThat(auditLogs.findAll().stream().filter(record -> "RATE_LIMIT".equals(record.getAction())))
                .hasSize(1);
        assertThat(auditLogs.findAll().stream().filter(record -> "LOGIN".equals(record.getAction())))
                .hasSize(MAX_FAILURES_PER_ADDRESS);
    }

    // Новый секрет действует сразу, прежний токена больше не даёт.
    @Test
    void afterTheSecretIsReplaced_onlyTheNewOneGivesAToken() throws Exception {
        JsonNode replaced = bodyOf(mockMvc.perform(post(CLIENTS + "/" + id + "/secret")
                .header(HttpHeaders.AUTHORIZATION, adminToken)).andExpect(status().isOk()));

        token(clientId, secret, "10.70.0.6").andExpect(invalidClient());
        token(clientId, replaced.get("clientSecret").asText(), "10.70.0.7").andExpect(status().isOk());
    }

    // Токен клиента принимается на внешнем API и нигде больше; токен пользователя на внешний API не проходит.
    @Test
    void theToken_worksOnTheExternalApiOnly() throws Exception {
        String clientToken = "Bearer " + bodyOf(token(clientId, secret, "10.70.0.8")).get("token").asText();

        // Эндпоинтов внешнего API в auth нет: 404 значит, что токен принят.
        mockMvc.perform(get("/api/ext/v1/payment-links").header(HttpHeaders.AUTHORIZATION, clientToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/users").header(HttpHeaders.AUTHORIZATION, clientToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(CLIENTS).header(HttpHeaders.AUTHORIZATION, clientToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/ext/v1/payment-links").header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/ext/v1/payment-links")).andExpect(status().isUnauthorized());
    }

    // Фильтр токена видит адрес как пришёл; закодированную букву в нём ловит правило SecurityConfig.
    @Test
    void anEncodedExternalPath_doesNotLetAUserTokenIn() throws Exception {
        mockMvc.perform(get(URI.create("/api/%65xt/v1/payment-links")).header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isForbidden());
    }

    private JsonNode issue(String name, List<Integer> terminalIds, Boolean dmsLinksAllowed) throws Exception {
        return bodyOf(mockMvc.perform(post(CLIENTS)
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new CreateApiClientRequest(name, "comp-01", terminalIds, dmsLinksAllowed))))
                .andExpect(status().isCreated()));
    }

    private void revoke() throws Exception {
        mockMvc.perform(post(CLIENTS + "/" + id + "/revoke").header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk());
    }

    private List<Integer> terminalsOfClient() {
        return jdbcTemplate.queryForList(
                "SELECT terminal_id FROM api_client_terminals WHERE api_client_id = ?", Integer.class,
                UUID.fromString(id));
    }

    private ResultActions token(String clientId, String clientSecret, String clientIp) throws Exception {
        return raw(objectMapper.writeValueAsString(new ApiTokenRequest(clientId, clientSecret)), clientIp);
    }

    private ResultActions raw(String body, String clientIp) throws Exception {
        MockHttpServletRequestBuilder request = post(TOKEN).contentType(MediaType.APPLICATION_JSON).content(body);
        request.with(servletRequest -> {
            servletRequest.setRemoteAddr(clientIp);
            return servletRequest;
        });
        return mockMvc.perform(request);
    }

    private static org.springframework.test.web.servlet.ResultMatcher invalidClient() {
        return result -> {
            status().isUnauthorized().match(result);
            jsonPath("$.code", is("INVALID_CLIENT")).match(result);
            jsonPath("$.message", is("Invalid client credentials")).match(result);
        };
    }

    private JsonNode bodyOf(ResultActions result) throws Exception {
        return objectMapper.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private AuditLog single(String action) {
        List<AuditLog> records = auditLogs.findAll().stream()
                .filter(record -> action.equals(record.getAction()))
                .toList();
        assertThat(records).as("journal records with action " + action).hasSize(1);
        return records.getFirst();
    }
}
