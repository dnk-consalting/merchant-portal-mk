package az.millikart.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import az.millikart.auth.domain.Company;
import az.millikart.auth.domain.User;
import az.millikart.auth.dto.CreateApiClientRequest;
import az.millikart.auth.dto.CreateUserRequest;
import az.millikart.auth.dto.UpdateApiClientRequest;
import az.millikart.auth.dto.UpdateUserRequest;
import az.millikart.auth.repository.CompanyRepository;
import az.millikart.auth.repository.UserRepository;
import az.millikart.common.audit.AuditLog;
import az.millikart.common.audit.AuditOutcome;
import az.millikart.common.security.JwtProvider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

// Клиентов внешнего API выпускает только администратор; секрет виден один раз и хранится хэшем.
@SpringBootTest
@AutoConfigureMockMvc
class ApiClientIntegrationTest {

    private static final String ADMIN = "admin@millikart.az";
    private static final String CLIENTS = "/api/v1/api-clients";

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private CompanyRepository companyRepository;
    @Autowired private AuditLogTestRepository auditLogs;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private DataSource dataSource;

    private int first;
    private int second;
    private int foreign;
    private String adminToken;

    @BeforeEach
    void setUp() {
        TerminalFixture.ensureSchema(dataSource);
        ApiClientFixture.clean(jdbcTemplate);
        TerminalFixture.clean(jdbcTemplate);
        userRepository.deleteAll();
        companyRepository.deleteAll();
        companyRepository.save(Company.builder().id("comp-01").name("MilliKart LLC").status("ACTIVE").build());
        companyRepository.save(Company.builder().id("comp-02").name("Other LLC").status("ACTIVE").build());
        companyRepository.save(Company.builder().id("comp-gone").name("Closed LLC").status("DELETED").build());
        first = TerminalFixture.terminalOf(jdbcTemplate, "comp-01");
        second = TerminalFixture.extraTerminalOf(jdbcTemplate, "comp-01", 1);
        foreign = TerminalFixture.terminalOf(jdbcTemplate, "comp-02");
        adminToken = token(ADMIN, "SYSTEM_ADMIN", null);
        auditLogs.deleteAll();
    }

    // Другие тесты чистят компании, а на них ссылается клиент: строки за собой убираем.
    @AfterEach
    void tearDown() {
        ApiClientFixture.clean(jdbcTemplate);
        TerminalFixture.clean(jdbcTemplate);
    }

    @Test
    void admin_issuesAClient_andTheSecretIsStoredAsAHashOnly() throws Exception {
        JsonNode issued = bodyOf(create(adminToken, "Shop backend", "comp-01", List.of(second, first, first), null)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.client.clientId", matchesPattern("mpc_[0-9a-f]{16}")))
                .andExpect(jsonPath("$.client.name", is("Shop backend")))
                .andExpect(jsonPath("$.client.companyId", is("comp-01")))
                .andExpect(jsonPath("$.client.status", is("ACTIVE")))
                .andExpect(jsonPath("$.client.dmsLinksAllowed", is(false)))
                .andExpect(jsonPath("$.client.terminalIds", contains(first, second)))
                .andExpect(jsonPath("$.client.createdBy", is(ADMIN)))
                .andExpect(jsonPath("$.client.revokedAt", nullValue()))
                .andExpect(jsonPath("$.clientSecret", matchesPattern("[A-Za-z0-9_-]{43}"))));
        String clientId = issued.get("client").get("clientId").asText();
        String secret = issued.get("clientSecret").asText();

        String storedHash = jdbcTemplate.queryForObject(
                "SELECT secret_hash FROM api_clients WHERE client_id = ?", String.class, clientId);
        assertThat(storedHash).isEqualTo(sha256Hex(secret)).isNotEqualTo(secret);

        AuditLog record = single("CREATE");
        assertThat(record.getOutcome()).isEqualTo(AuditOutcome.SUCCESS);
        assertThat(record.getEntityType()).isEqualTo("API_CLIENT");
        assertThat(record.getEntityId()).isEqualTo(clientId);
        assertThat(record.getPerformedBy()).isEqualTo(ADMIN);
        assertThat(record.getCompanyId()).isEqualTo("comp-01");
        assertThat(record.getDetails()).contains("Shop backend", "[" + first + ", " + second + "]")
                .doesNotContain(secret, storedHash);
    }

    // Секрет и его хэш есть только в ответе выпуска: ни чтение, ни список их не отдают.
    @Test
    void theSecret_isNeverReturnedAgain() throws Exception {
        JsonNode issued = bodyOf(create(adminToken, "Shop backend", "comp-01", List.of(first), true)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.client.dmsLinksAllowed", is(true))));
        String id = issued.get("client").get("id").asText();
        String secret = issued.get("clientSecret").asText();

        String one = mockMvc.perform(get(CLIENTS + "/" + id).header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.clientId", is(issued.get("client").get("clientId").asText())))
                .andReturn().getResponse().getContentAsString();
        String list = mockMvc.perform(get(CLIENTS).header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.content[0].terminalIds", contains(first)))
                .andReturn().getResponse().getContentAsString();

        assertThat(one).doesNotContain(secret, sha256Hex(secret), "clientSecret", "secretHash");
        assertThat(list).doesNotContain(secret, sha256Hex(secret), "clientSecret", "secretHash");
    }

    // Без терминалов клиент не выпускается: пустой список не значит «вся компания».
    @Test
    void aClient_needsAtLeastOneTerminalOfItsCompany() throws Exception {
        create(adminToken, "No terminals", "comp-01", null, null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("An API client needs at least one terminal")));
        create(adminToken, "No terminals", "comp-01", List.of(), null)
                .andExpect(status().isBadRequest());
        create(adminToken, "Foreign terminal", "comp-01", List.of(first, foreign), null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("Terminals [" + foreign + "] do not belong to company comp-01")));
        create(adminToken, "Unknown company", "comp-none", List.of(first), null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("Company not found")));
        create(adminToken, "Deleted company", "comp-gone", List.of(first), null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("Company not found")));
        create(adminToken, "  ", "comp-01", List.of(first), null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("Name is required")));

        assertThat(clientCount()).isZero();
    }

    // Остальным ролям отказ на каждое действие, с записью в журнал, и до поиска клиента.
    @ParameterizedTest
    @ValueSource(strings = {"COMPANY_HEAD", "COMPANY_MANAGER", "COMPANY_EMPLOYEE", "AUDITOR", "UNKNOWN_ROLE"})
    void everyRoleButTheAdmin_isRefused(String role) throws Exception {
        String id = bodyOf(create(adminToken, "Shop backend", "comp-01", List.of(first), null))
                .get("client").get("id").asText();
        auditLogs.deleteAll();
        String other = token("user@comp01.com", role, "comp-01");

        create(other, "Mine", "comp-01", List.of(first), null).andExpect(status().isForbidden());
        mockMvc.perform(get(CLIENTS).header(HttpHeaders.AUTHORIZATION, other)).andExpect(status().isForbidden());
        mockMvc.perform(get(CLIENTS + "/" + id).header(HttpHeaders.AUTHORIZATION, other))
                .andExpect(status().isForbidden());
        update(other, id, new UpdateApiClientRequest("Renamed", null, null)).andExpect(status().isForbidden());
        mockMvc.perform(post(CLIENTS + "/" + id + "/secret").header(HttpHeaders.AUTHORIZATION, other))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(CLIENTS + "/" + id + "/revoke").header(HttpHeaders.AUTHORIZATION, other))
                .andExpect(status().isForbidden());
        // Несуществующий клиент — тот же отказ, а не 404.
        mockMvc.perform(get(CLIENTS + "/" + UUID.randomUUID()).header(HttpHeaders.AUTHORIZATION, other))
                .andExpect(status().isForbidden());

        List<AuditLog> denied = auditLogs.findAll();
        assertThat(denied).hasSize(7).allSatisfy(record -> {
            assertThat(record.getOutcome()).isEqualTo(AuditOutcome.DENIED);
            assertThat(record.getEntityType()).isEqualTo("API_CLIENT");
            assertThat(record.getPerformedBy()).isEqualTo("user@comp01.com");
            assertThat(record.getCompanyId()).isEqualTo("comp-01");
        });
        assertThat(clientCount()).isEqualTo(1);
        assertThat(statusOf(id)).isEqualTo("ACTIVE");
    }

    // Токен заблокированного администратора живёт ещё до 15 минут: ключ по нему не выпустить.
    @Test
    void aBlockedAdmin_withALiveToken_isRefused() throws Exception {
        User blocked = userRepository.save(User.builder()
                .username("blocked@millikart.az")
                .passwordHash(passwordEncoder.encode("AdminPassword123!"))
                .fullName("Blocked Admin")
                .role("SYSTEM_ADMIN")
                .status("BLOCKED")
                .build());
        String token = "Bearer " + jwtProvider.generateToken(
                blocked.getId().toString(), blocked.getUsername(), "SYSTEM_ADMIN", null);

        create(token, "Shop backend", "comp-01", List.of(first), null).andExpect(status().isForbidden());

        assertThat(clientCount()).isZero();
        assertThat(single("CREATE").getOutcome()).isEqualTo(AuditOutcome.DENIED);
    }

    // Токен клиента внешнего API не управляет клиентами: за пределами внешнего API он не действует.
    @Test
    void anApiClientToken_cannotManageClients() throws Exception {
        String client = token("mpc_3f2a9c1b7d4e5a60", "API_CLIENT", "comp-01");

        create(client, "Self-made", "comp-01", List.of(first), null).andExpect(status().isForbidden());
        mockMvc.perform(get(CLIENTS).header(HttpHeaders.AUTHORIZATION, client)).andExpect(status().isForbidden());

        assertThat(clientCount()).isZero();
    }

    @Test
    void update_changesNameTerminalsAndTheDmsRight_andRecordsWhatChanged() throws Exception {
        JsonNode issued = bodyOf(create(adminToken, "Shop backend", "comp-01", List.of(first), null));
        String id = issued.get("client").get("id").asText();
        auditLogs.deleteAll();

        update(adminToken, id, new UpdateApiClientRequest("Shop v2", List.of(second, first), true))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name", is("Shop v2")))
                .andExpect(jsonPath("$.terminalIds", contains(first, second)))
                .andExpect(jsonPath("$.dmsLinksAllowed", is(true)))
                .andExpect(jsonPath("$.clientId", is(issued.get("client").get("clientId").asText())));

        AuditLog record = single("UPDATE");
        assertThat(record.getEntityId()).isEqualTo(issued.get("client").get("clientId").asText());
        assertThat(record.getCompanyId()).isEqualTo("comp-01");
        assertThat(record.getDetails()).isEqualTo("Changed name \"Shop backend\" -> \"Shop v2\"; terminals ["
                + first + "] -> [" + first + ", " + second + "]; DMS links allowed");
    }

    // Правка без изменений в журнал не идёт; список терминалов пустым не оставить и чужим не дополнить.
    @Test
    void update_withoutAChange_writesNothing_andKeepsTheTerminalRules() throws Exception {
        String id = bodyOf(create(adminToken, "Shop backend", "comp-01", List.of(first), null))
                .get("client").get("id").asText();
        auditLogs.deleteAll();

        update(adminToken, id, new UpdateApiClientRequest("Shop backend", List.of(first), false))
                .andExpect(status().isOk());
        update(adminToken, id, new UpdateApiClientRequest(null, null, null)).andExpect(status().isOk());
        update(adminToken, id, new UpdateApiClientRequest(null, List.of(), null))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("An API client needs at least one terminal")));
        update(adminToken, id, new UpdateApiClientRequest(null, List.of(foreign), null))
                .andExpect(status().isBadRequest());
        update(adminToken, id, new UpdateApiClientRequest(" ", null, null))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("Name is required")));

        assertThat(auditLogs.findAll()).isEmpty();
        assertThat(terminalsOf(id)).containsExactly(first);
    }

    // Новый секрет заменяет прежний: хэш в базе другой, в ответе — новый секрет.
    @Test
    void replacingTheSecret_storesANewHash_andRecordsIt() throws Exception {
        JsonNode issued = bodyOf(create(adminToken, "Shop backend", "comp-01", List.of(first), null));
        String id = issued.get("client").get("id").asText();
        String oldSecret = issued.get("clientSecret").asText();
        auditLogs.deleteAll();

        JsonNode replaced = bodyOf(mockMvc.perform(post(CLIENTS + "/" + id + "/secret")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.client.id", is(id)))
                .andExpect(jsonPath("$.clientSecret", matchesPattern("[A-Za-z0-9_-]{43}"))));
        String newSecret = replaced.get("clientSecret").asText();

        assertThat(newSecret).isNotEqualTo(oldSecret);
        assertThat(jdbcTemplate.queryForObject("SELECT secret_hash FROM api_clients WHERE id = ?",
                String.class, UUID.fromString(id))).isEqualTo(sha256Hex(newSecret));
        AuditLog record = single("SECRET_CHANGE");
        assertThat(record.getOutcome()).isEqualTo(AuditOutcome.SUCCESS);
        assertThat(record.getEntityId()).isEqualTo(issued.get("client").get("clientId").asText());
        assertThat(record.getDetails()).doesNotContain(newSecret, oldSecret);
    }

    // Отзыв необратим: повтор ничего не меняет и не пишет, править и менять секрет больше нельзя.
    @Test
    void revoke_isFinal_andRepeatingItChangesNothing() throws Exception {
        String id = bodyOf(create(adminToken, "Shop backend", "comp-01", List.of(first), null))
                .get("client").get("id").asText();
        auditLogs.deleteAll();

        mockMvc.perform(post(CLIENTS + "/" + id + "/revoke").header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("REVOKED")))
                .andExpect(jsonPath("$.terminalIds", contains(first)));
        String revokedAt = revokedAtOf(id);
        mockMvc.perform(post(CLIENTS + "/" + id + "/revoke").header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("REVOKED")));

        assertThat(revokedAtOf(id)).isNotNull().isEqualTo(revokedAt);
        assertThat(single("BLOCK").getOutcome()).isEqualTo(AuditOutcome.SUCCESS);

        update(adminToken, id, new UpdateApiClientRequest("Renamed", null, null))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("API client is revoked and cannot be changed; issue a new one")));
        mockMvc.perform(post(CLIENTS + "/" + id + "/secret").header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isBadRequest());
    }

    @Test
    void anUnknownClient_is404_andAMalformedIdIs400() throws Exception {
        String unknown = CLIENTS + "/" + UUID.randomUUID();

        mockMvc.perform(get(unknown).header(HttpHeaders.AUTHORIZATION, adminToken)).andExpect(status().isNotFound());
        update(adminToken, UUID.randomUUID().toString(), new UpdateApiClientRequest("Renamed", null, null))
                .andExpect(status().isNotFound());
        mockMvc.perform(post(unknown + "/secret").header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(post(unknown + "/revoke").header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(get(CLIENTS + "/not-a-uuid").header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isBadRequest());
    }

    // Список — страницами, новые первыми, с фильтром по компании; отозванные в нём остаются.
    @Test
    void list_isPaged_newestFirst_andFiltersByCompany() throws Exception {
        String older = bodyOf(create(adminToken, "First", "comp-01", List.of(first), null))
                .get("client").get("id").asText();
        String newer = bodyOf(create(adminToken, "Second", "comp-01", List.of(second), null))
                .get("client").get("id").asText();
        create(adminToken, "Other company", "comp-02", List.of(foreign), null).andExpect(status().isCreated());
        // Время создания задаём сами: три клиента за миллисекунду иначе не упорядочить.
        jdbcTemplate.update("UPDATE api_clients SET created_at = TIMESTAMP '2026-01-01 10:00:00' WHERE id = ?",
                UUID.fromString(older));
        jdbcTemplate.update("UPDATE api_clients SET created_at = TIMESTAMP '2026-01-02 10:00:00' WHERE id = ?",
                UUID.fromString(newer));
        mockMvc.perform(post(CLIENTS + "/" + older + "/revoke").header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk());

        mockMvc.perform(get(CLIENTS).param("companyId", "comp-01").header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(2)))
                .andExpect(jsonPath("$.content[0].id", is(newer)))
                .andExpect(jsonPath("$.content[0].terminalIds", contains(second)))
                .andExpect(jsonPath("$.content[1].id", is(older)))
                .andExpect(jsonPath("$.content[1].status", is("REVOKED")));
        mockMvc.perform(get(CLIENTS).param("size", "1").param("page", "-5")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(3)))
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.number", is(0)));
        mockMvc.perform(get(CLIENTS).param("companyId", "comp-none").header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(0)));
    }

    // Клиент внешнего API — не пользователь: эту роль учётке не дать ни при создании, ни правкой.
    @Test
    void theApiClientRole_cannotBeGivenToAUser() throws Exception {
        mockMvc.perform(post("/api/v1/users")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateUserRequest(
                                "robot@comp01.com", "UserPassword123!", "Robot", "API_CLIENT", "comp-01", null, null))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("Role API_CLIENT is not a user role")));
        User manager = userRepository.save(User.builder()
                .username("manager@comp01.com")
                .passwordHash(passwordEncoder.encode("UserPassword123!"))
                .fullName("Manager")
                .role("COMPANY_MANAGER")
                .companyId("comp-01")
                .status("ACTIVE")
                .build());

        mockMvc.perform(patch("/api/v1/users/" + manager.getId())
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new UpdateUserRequest(null, "API_CLIENT", null, null, null, null, null))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("Role API_CLIENT is not a user role")));

        assertThat(userRepository.findByUsername("robot@comp01.com")).isEmpty();
        assertThat(userRepository.findById(manager.getId()).orElseThrow().getRole()).isEqualTo("COMPANY_MANAGER");
    }

    private ResultActions create(String token, String name, String companyId, List<Integer> terminalIds,
                                 Boolean dmsLinksAllowed) throws Exception {
        return mockMvc.perform(post(CLIENTS)
                .header(HttpHeaders.AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(
                        new CreateApiClientRequest(name, companyId, terminalIds, dmsLinksAllowed))));
    }

    private ResultActions update(String token, String id, UpdateApiClientRequest request) throws Exception {
        return mockMvc.perform(patch(CLIENTS + "/" + id)
                .header(HttpHeaders.AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(request)));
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

    private int clientCount() {
        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM api_clients", Integer.class);
        return count == null ? 0 : count;
    }

    private String statusOf(String id) {
        return jdbcTemplate.queryForObject("SELECT status FROM api_clients WHERE id = ?", String.class,
                UUID.fromString(id));
    }

    private String revokedAtOf(String id) {
        return jdbcTemplate.queryForObject("SELECT CAST(revoked_at AS VARCHAR) FROM api_clients WHERE id = ?",
                String.class, UUID.fromString(id));
    }

    private List<Integer> terminalsOf(String id) {
        return jdbcTemplate.queryForList(
                "SELECT terminal_id FROM api_client_terminals WHERE api_client_id = ? ORDER BY terminal_id",
                Integer.class, UUID.fromString(id));
    }

    private String token(String username, String role, String companyId) {
        return "Bearer " + jwtProvider.generateToken(UUID.randomUUID().toString(), username, role, companyId);
    }

    private static String sha256Hex(String value) throws Exception {
        return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    }
}
