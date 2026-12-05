package az.millikart.directory;

import static az.millikart.directory.DirectoryTestFixtures.company;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import az.millikart.directory.domain.Terminal;
import az.millikart.directory.domain.TerminalStatus;
import az.millikart.directory.domain.TerminalStatusSource;
import az.millikart.directory.dto.CreateCompanyRequest;
import az.millikart.directory.dto.CreateTerminalRequest;
import az.millikart.directory.dto.UpdateCompanyRequest;
import az.millikart.directory.dto.UpdateTerminalRequest;
import az.millikart.directory.repository.CompanyRepository;
import az.millikart.directory.repository.TerminalRepository;
import az.millikart.common.audit.AuditLog;
import az.millikart.common.audit.AuditOutcome;
import az.millikart.common.security.CredentialCipher;
import az.millikart.common.security.JwtProvider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
public class DirectoryIntegrationTest {

    // userId должен быть UUID: по нему ищутся назначенные терминалы.
    private static final String EMPLOYEE_ID = "44444444-4444-4444-4444-444444444444";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private CompanyRepository companyRepository;

    @Autowired
    private TerminalRepository terminalRepository;

    @Autowired
    private AuditLogTestRepository auditLogRepository;

    @Autowired
    private JwtProvider jwtProvider;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private CredentialCipher credentialCipher;

    @Autowired
    private ApplicationContext applicationContext;

    @Autowired
    private az.millikart.directory.service.TerminalStatusReconciliationService terminalReconciliation;

    private String adminToken;
    private String headTokenCompany1;
    private String headTokenCompany2;
    private String managerTokenCompany1;
    private String employeeTokenCompany1;
    private String auditorToken;
    private String unknownRoleToken;

    @BeforeEach
    public void setup() {
        auditLogRepository.deleteAll();
        jdbcTemplate.update("DELETE FROM user_terminals");
        terminalRepository.deleteAll();
        companyRepository.deleteAll();
        DirectoryTestFixtures.providerLogins(jdbcTemplate, "comp-01", "comp-02", "comp-03", "new-login");

        adminToken = "Bearer " + jwtProvider.generateToken("000", "admin@millikart.az", "SYSTEM_ADMIN", null);
        headTokenCompany1 = "Bearer " + jwtProvider.generateToken("111", "head@comp1.com", "COMPANY_HEAD", "comp-01");
        headTokenCompany2 = "Bearer " + jwtProvider.generateToken("222", "head@comp2.com", "COMPANY_HEAD", "comp-02");
        managerTokenCompany1 = "Bearer " + jwtProvider.generateToken("333", "manager@comp1.com", "COMPANY_MANAGER", "comp-01");
        employeeTokenCompany1 = "Bearer " + jwtProvider.generateToken(EMPLOYEE_ID, "employee@comp1.com", "COMPANY_EMPLOYEE", "comp-01");
        auditorToken = "Bearer " + jwtProvider.generateToken("555", "auditor@millikart.az", "AUDITOR", null);
        // Неизвестная роль: в сервисы она придёт как null.
        unknownRoleToken = "Bearer " + jwtProvider.generateToken("666", "hacker@comp1.com", "HACKER", "comp-01");
    }

    @Test
    public void testCompanyLifecycleAndAudit() throws Exception {
        CreateCompanyRequest createRequest = company("comp-01", "MilliKart LLC");
        mockMvc.perform(post("/api/v1/companies")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(createRequest)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id", is("comp-01")))
                .andExpect(jsonPath("$.name", is("MilliKart LLC")))
                .andExpect(jsonPath("$.createdBy", is("admin@millikart.az")))
                .andExpect(jsonPath("$.createdAt", notNullValue()));

        CreateCompanyRequest createRequest2 = company("comp-02", "Other LLC");
        mockMvc.perform(post("/api/v1/companies")
                        .header(HttpHeaders.AUTHORIZATION, headTokenCompany1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(createRequest2)))
                .andExpect(status().isForbidden());

        UpdateCompanyRequest updateRequest = new UpdateCompanyRequest("MilliKart Global LLC", "ACTIVE", null, null, null);
        mockMvc.perform(patch("/api/v1/companies/comp-01")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(updateRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name", is("MilliKart Global LLC")))
                .andExpect(jsonPath("$.updatedBy", is("admin@millikart.az")));

        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("entityType", "COMPANY")
                        .param("entityId", "comp-01")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(2))) // CREATE + UPDATE
                .andExpect(jsonPath("$.totalElements", is(2)))
                .andExpect(jsonPath("$.content[0].performedBy", is("admin@millikart.az")))
                .andExpect(jsonPath("$.content[0].action", is("UPDATE")))
                .andExpect(jsonPath("$.content[1].action", is("CREATE")));
    }

    // Правкой ставятся только ACTIVE и INACTIVE: DELETED удалил бы компанию в обход удаления и журнала.
    @Test
    public void companyStatus_isOnlyActiveOrInactive() throws Exception {
        createCompany("comp-01", "MilliKart LLC");

        for (String status : List.of("DELETED", "BLOCKED", "active", " INACTIVE")) {
            mockMvc.perform(patch("/api/v1/companies/comp-01")
                            .header(HttpHeaders.AUTHORIZATION, adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(new UpdateCompanyRequest("Renamed LLC", status, null, null, null))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message", is("Company status must be ACTIVE or INACTIVE")));
        }
        assertThat(companyRepository.findById("comp-01").orElseThrow().getStatus()).isEqualTo("ACTIVE");
        assertThat(companyRepository.findById("comp-01").orElseThrow().getName()).isEqualTo("MilliKart LLC");

        mockMvc.perform(patch("/api/v1/companies/comp-01")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new UpdateCompanyRequest(null, "INACTIVE", null, null, null))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("INACTIVE")));
        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("entityType", "COMPANY")
                        .param("entityId", "comp-01")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(3))) // CREATE + UPDATE + BLOCK, отказы не пишутся
                .andExpect(jsonPath("$.content[?(@.action == 'BLOCK')]", hasSize(1)));
    }

    // Терминалы заводит только администратор; по тексту отказа руководитель не узнает, есть ли такой rid у провайдера.
    @Test
    public void headCannotLinkAProviderTerminalByRid() throws Exception {
        mockMvc.perform(post("/api/v1/companies")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(company("comp-01", "MilliKart LLC"))))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/v1/terminals")
                        .header(HttpHeaders.AUTHORIZATION, headTokenCompany1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new CreateTerminalRequest("comp-01", "E1120020", null))))
                .andExpect(status().isForbidden());
    }

    @Test
    public void testTerminalLifecycleAndRBAC() throws Exception {
        CreateCompanyRequest createComp = company("comp-01", "MilliKart LLC");
        mockMvc.perform(post("/api/v1/companies")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(createComp)))
                .andExpect(status().isCreated());

        DirectoryTestFixtures.companyTerminal(jdbcTemplate, "comp-01", "E1120020", "Main Terminal", "BS00001");
        String created = mockMvc.perform(post("/api/v1/terminals")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateTerminalRequest("comp-01", "E1120020", null))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id", notNullValue()))
                .andExpect(jsonPath("$.name", is("Main Terminal")))
                .andExpect(jsonPath("$.login", is("TerminalSys/BS00001")))
                .andExpect(jsonPath("$.terminalRid", is("TID-E1120020")))
                .andExpect(jsonPath("$.createdBy", is("admin@millikart.az")))
                .andReturn().getResponse().getContentAsString();
        int terminalId = objectMapper.readTree(created).get("id").asInt();

        DirectoryTestFixtures.providerTerminal(jdbcTemplate, "E1120021", "Unauthorized Terminal", "BS00002");
        CreateTerminalRequest createTerminalForbidden = new CreateTerminalRequest("comp-01", "E1120021", null);

        mockMvc.perform(post("/api/v1/terminals")
                        .header(HttpHeaders.AUTHORIZATION, headTokenCompany2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(createTerminalForbidden)))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/terminals")
                        .header(HttpHeaders.AUTHORIZATION, headTokenCompany1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.totalElements", is(1)))
                .andExpect(jsonPath("$.content[0].id", is(terminalId)));

        // Терминалы блокируются, а не удаляются.
        mockMvc.perform(patch("/api/v1/terminals/" + terminalId)
                        .header(HttpHeaders.AUTHORIZATION, headTokenCompany1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new UpdateTerminalRequest(null, null, TerminalStatus.BLOCKED, null))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("BLOCKED")));

        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("entityType", "TERMINAL")
                        .param("entityId", String.valueOf(terminalId))
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(greaterThanOrEqualTo(2)))); // CREATE + UPDATE + BLOCK
    }

    // Права проверяются при каждом чтении: с кэшем на getTerminal чужая компания получила бы терминал.
    @Test
    public void getTerminal_afterAnotherCompanyFetchedIt_stillReturns403() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        createCompany("comp-02", "Other LLC");
        int terminalId = createTerminal("Cached Terminal", "comp-01", adminToken);

        // Первым терминал читает владелец.
        mockMvc.perform(get("/api/v1/terminals/" + terminalId)
                        .header(HttpHeaders.AUTHORIZATION, headTokenCompany1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id", is(terminalId)))
                .andExpect(jsonPath("$.companyId", is("comp-01")));

        // Чужая компания после этого всё равно получает отказ.
        mockMvc.perform(get("/api/v1/terminals/" + terminalId)
                        .header(HttpHeaders.AUTHORIZATION, headTokenCompany2))
                .andExpect(status().isForbidden());
    }

    // То же для компаний.
    @Test
    public void getCompany_afterAdminFetchedIt_stillReturns403ForForeignCompany() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        createCompany("comp-02", "Other LLC");

        mockMvc.perform(get("/api/v1/companies/comp-01")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id", is("comp-01")));

        mockMvc.perform(get("/api/v1/companies/comp-01")
                        .header(HttpHeaders.AUTHORIZATION, headTokenCompany2))
                .andExpect(status().isForbidden());
    }

    // Номер терминала выдаёт база, присланный клиентом id не учитывается.
    @Test
    public void createTerminal_numberIsAssignedByTheDatabase_andASentIdIsIgnored() throws Exception {
        createCompany("comp-01", "MilliKart LLC");

        int first = createTerminal("First Terminal", "comp-01", adminToken);
        DirectoryTestFixtures.companyTerminal(jdbcTemplate, "comp-01", "RID-SECOND", "Second Terminal", "BS00002");
        String body = mockMvc.perform(post("/api/v1/terminals")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"id": 424242, "companyId": "comp-01", "merchantRid": "RID-SECOND"}"""))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        int second = objectMapper.readTree(body).get("id").asInt();

        org.junit.jupiter.api.Assertions.assertNotEquals(424242, second);
        org.junit.jupiter.api.Assertions.assertTrue(second > first, "numbers come from one growing sequence");
    }

    // Для записи в терминалы нужна роль, совпавшей компании мало.

    @Test
    public void createTerminal_asEmployee_returns403() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        DirectoryTestFixtures.providerTerminal(jdbcTemplate, "RID-EMPLOYEE", "Employee Terminal", "BS00003");

        CreateTerminalRequest request = new CreateTerminalRequest("comp-01", "RID-EMPLOYEE", null);

        mockMvc.perform(post("/api/v1/terminals")
                        .header(HttpHeaders.AUTHORIZATION, employeeTokenCompany1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isForbidden());
    }

    @Test
    public void updateTerminal_asEmployee_returns403() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        int terminalId = createTerminal("Main Terminal", "comp-01", adminToken);

        UpdateTerminalRequest request = new UpdateTerminalRequest("Renamed by employee", null, null, null);

        mockMvc.perform(patch("/api/v1/terminals/" + terminalId)
                        .header(HttpHeaders.AUTHORIZATION, employeeTokenCompany1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/terminals/" + terminalId)
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name", is("Main Terminal")));
    }

    // Терминалы не удаляются: DELETE отвечает 405, а не 404.
    @Test
    public void deleteTerminal_isNotSupported_returns405() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        int terminalId = createTerminal("Main Terminal", "comp-01", adminToken);

        mockMvc.perform(delete("/api/v1/terminals/" + terminalId)
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isMethodNotAllowed());

        mockMvc.perform(get("/api/v1/terminals/" + terminalId)
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk());
    }

    // Менеджер терминалы не заводит: справочник провайдера видит только администратор.
    @Test
    public void createTerminal_asManager_returns403() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        DirectoryTestFixtures.providerTerminal(jdbcTemplate, "RID-MANAGER", "Manager Terminal", "BS00004");

        mockMvc.perform(post("/api/v1/terminals")
                        .header(HttpHeaders.AUTHORIZATION, managerTokenCompany1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateTerminalRequest("comp-01", "RID-MANAGER", null))))
                .andExpect(status().isForbidden());

        assertThat(terminalRepository.findByMerchantRid("RID-MANAGER")).isEmpty();
    }

    @Test
    public void createTerminal_withUnknownRole_returns403() throws Exception {
        createCompany("comp-01", "MilliKart LLC");

        CreateTerminalRequest request = new CreateTerminalRequest("comp-01", "RID-UNKNOWN", null);

        mockMvc.perform(post("/api/v1/terminals")
                        .header(HttpHeaders.AUTHORIZATION, unknownRoleToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isForbidden());
    }

    @Test
    public void createTerminal_asAuditor_returns403() throws Exception {
        createCompany("comp-01", "MilliKart LLC");

        CreateTerminalRequest request = new CreateTerminalRequest("comp-01", "RID-AUDITOR", null);

        mockMvc.perform(post("/api/v1/terminals")
                        .header(HttpHeaders.AUTHORIZATION, auditorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isForbidden());
    }

    // Сотрудник видит только назначенные терминалы, руководитель — все терминалы компании.

    @Test
    public void listTerminals_asEmployee_returnsOnlyAssignedTerminals() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        createCompany("comp-02", "Other LLC");
        int own = createTerminal("Own Terminal", "comp-01", adminToken);
        createTerminal("Unassigned Terminal", "comp-01", adminToken);
        createTerminal("Foreign Terminal", "comp-02", adminToken);
        assignToEmployee(own);

        mockMvc.perform(get("/api/v1/terminals")
                        .header(HttpHeaders.AUTHORIZATION, employeeTokenCompany1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.content[0].id", is(own)))
                .andExpect(jsonPath("$.totalElements", is(1)));
        mockMvc.perform(get("/api/v1/terminals/options")
                        .header(HttpHeaders.AUTHORIZATION, employeeTokenCompany1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id", is(own)));
        mockMvc.perform(get("/api/v1/terminals")
                        .header(HttpHeaders.AUTHORIZATION, headTokenCompany1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(2)));
    }

    // Сотрудник без назначений видит пустой список, а не всю компанию.
    @Test
    public void listTerminals_asEmployeeWithoutAssignments_isEmpty() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        createTerminal("Own Terminal", "comp-01", adminToken);

        mockMvc.perform(get("/api/v1/terminals")
                        .header(HttpHeaders.AUTHORIZATION, employeeTokenCompany1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(0)));
        mockMvc.perform(get("/api/v1/terminals/options")
                        .header(HttpHeaders.AUTHORIZATION, employeeTokenCompany1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    public void getTerminal_asEmployee_onlyAnAssignedOne() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        createCompany("comp-02", "Other LLC");
        int own = createTerminal("Own Terminal", "comp-01", adminToken);
        int unassigned = createTerminal("Unassigned Terminal", "comp-01", adminToken);
        int foreign = createTerminal("Foreign Terminal", "comp-02", adminToken);
        assignToEmployee(own);

        mockMvc.perform(get("/api/v1/terminals/" + own)
                        .header(HttpHeaders.AUTHORIZATION, employeeTokenCompany1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id", is(own)))
                .andExpect(jsonPath("$.companyId", is("comp-01")));

        mockMvc.perform(get("/api/v1/terminals/" + unassigned)
                        .header(HttpHeaders.AUTHORIZATION, employeeTokenCompany1))
                .andExpect(status().isForbidden());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE entity_id = ? AND outcome = 'DENIED' AND company_id = 'comp-01'",
                Integer.class, String.valueOf(unassigned)))
                .as("the head of the company sees the employee reaching for a terminal not assigned to it")
                .isEqualTo(1);

        mockMvc.perform(get("/api/v1/terminals/" + foreign)
                        .header(HttpHeaders.AUTHORIZATION, employeeTokenCompany1))
                .andExpect(status().isForbidden());
    }

    // При переносе терминала в другую компанию назначения прежних сотрудников снимаются, и это видно в журнале.
    @Test
    public void movingATerminal_dropsItsEmployeeAssignments() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        createCompany("comp-02", "Other LLC");
        int terminalId = createTerminal("Main Shop", "comp-01", adminToken);
        String merchantRid = terminalRepository.findById(terminalId).orElseThrow().getMerchantRid();
        DirectoryTestFixtures.linkMerchant(jdbcTemplate, "comp-02", merchantRid);
        assignToEmployee(terminalId);

        mockMvc.perform(patch("/api/v1/terminals/" + terminalId)
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new UpdateTerminalRequest(null, "comp-02", null, null))))
                .andExpect(status().isOk());

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM user_terminals WHERE terminal_id = ?",
                Integer.class, terminalId)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT details FROM audit_logs WHERE entity_id = ? AND action = 'UPDATE' AND outcome = 'SUCCESS'",
                String.class, String.valueOf(terminalId)))
                .contains("Unassigned from 1 employee(s) of the previous company");
    }

    @Test
    public void createCompany_withoutProviderCredentials_isRejected() throws Exception {
        mockMvc.perform(post("/api/v1/companies")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"id\": \"comp-01\", \"name\": \"MilliKart LLC\"}"))
                .andExpect(status().isBadRequest());

        assertThat(companyRepository.existsById("comp-01")).isFalse();
    }

    // Пароль к провайдеру в базе зашифрован, в ответе его нет.
    @Test
    public void providerPassword_isStoredEncrypted_andNeverReturned() throws Exception {
        String body = mockMvc.perform(post("/api/v1/companies")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(company("comp-01", "MilliKart LLC"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.providerLogin", is("MultiMerchantSys/comp-01")))
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("secret-comp-01").doesNotContain("providerPassword");
        String stored = companyRepository.findById("comp-01").orElseThrow().getProviderPassword();
        assertThat(stored).isNotEqualTo("secret-comp-01");
        assertThat(credentialCipher.decrypt(stored)).isEqualTo("secret-comp-01");
    }

    // Слишком длинный пароль не должен давать 500 от базы; 100 самых «тяжёлых» символов ещё помещаются.
    @Test
    public void providerPassword_isCappedSoItsCiphertextFitsTheColumn() throws Exception {
        mockMvc.perform(post("/api/v1/companies")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateCompanyRequest(
                                "comp-02", "Other LLC", "MultiMerchantSys/comp-02", "€".repeat(101), null))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("Provider password must be at most 100 characters")));
        assertThat(companyRepository.existsById("comp-02")).isFalse();

        mockMvc.perform(post("/api/v1/companies")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateCompanyRequest(
                                "comp-01", "MilliKart LLC", "MultiMerchantSys/comp-01", "€".repeat(100), null))))
                .andExpect(status().isCreated());
        String stored = companyRepository.findById("comp-01").orElseThrow().getProviderPassword();
        assertThat(credentialCipher.decrypt(stored)).isEqualTo("€".repeat(100));
    }

    // Слишком длинное название не должно давать 500 от базы.
    @Test
    public void companyName_longerThanTheColumn_isABadRequest() throws Exception {
        mockMvc.perform(post("/api/v1/companies")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(company("comp-01", "x".repeat(256)))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("Company name must be at most 255 characters")));

        assertThat(companyRepository.existsById("comp-01")).isFalse();
    }

    // VÖEN — ровно 10 цифр, виден не только администратору; правка без него его не стирает.
    @Test
    public void companyTaxId_isTenDigits_shownToTheCompany_andChangedWithAJournalRecord() throws Exception {
        mockMvc.perform(post("/api/v1/companies")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateCompanyRequest(
                                "comp-01", "MilliKart LLC", "MultiMerchantSys/comp-01", "x", "12345"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("Tax ID (VÖEN) must be exactly 10 digits")));
        assertThat(companyRepository.existsById("comp-01")).isFalse();

        mockMvc.perform(post("/api/v1/companies")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateCompanyRequest(
                                "comp-01", "MilliKart LLC", "MultiMerchantSys/comp-01", "x", "1234567890"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.taxId", is("1234567890")));
        mockMvc.perform(get("/api/v1/companies/comp-01")
                        .header(HttpHeaders.AUTHORIZATION, headTokenCompany1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.taxId", is("1234567890")));

        mockMvc.perform(patch("/api/v1/companies/comp-01")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new UpdateCompanyRequest(null, null, null, null, "12345678901"))))
                .andExpect(status().isBadRequest());
        mockMvc.perform(patch("/api/v1/companies/comp-01")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new UpdateCompanyRequest(null, null, null, null, "0987654321"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.taxId", is("0987654321")));
        mockMvc.perform(patch("/api/v1/companies/comp-01")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new UpdateCompanyRequest("MilliKart Global LLC", null, null, null, null))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.taxId", is("0987654321")));

        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("entityType", "COMPANY")
                        .param("entityId", "comp-01")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[1].action", is("UPDATE")))
                .andExpect(jsonPath("$.content[1].details",
                        containsString("Tax ID changed from '1234567890' to '0987654321'")))
                .andExpect(jsonPath("$.content[2].details", containsString("tax ID 1234567890")));
    }

    // Логин к провайдеру видит и задаёт только администратор.
    @Test
    public void providerLogin_isShownOnlyToASystemAdmin() throws Exception {
        createCompany("comp-01", "MilliKart LLC");

        assertThat(providerLoginIn(mockMvc.perform(get("/api/v1/companies/comp-01")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()))
                .isEqualTo("MultiMerchantSys/comp-01");
        assertThat(providerLoginIn(mockMvc.perform(get("/api/v1/companies/comp-01")
                        .header(HttpHeaders.AUTHORIZATION, headTokenCompany1))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()))
                .isNull();
        String auditorList = mockMvc.perform(get("/api/v1/companies")
                        .header(HttpHeaders.AUTHORIZATION, auditorToken))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(auditorList).doesNotContain("MultiMerchantSys/comp-01");
    }

    @Test
    public void providerLogin_isUniqueAcrossCompanies() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        createCompany("comp-02", "Other LLC");

        mockMvc.perform(post("/api/v1/companies")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new CreateCompanyRequest("comp-03", "Third LLC", "MultiMerchantSys/comp-01", "x", null))))
                .andExpect(status().isConflict());
        mockMvc.perform(patch("/api/v1/companies/comp-02")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"providerLogin\": \"MultiMerchantSys/comp-01\"}"))
                .andExpect(status().isConflict());

        assertThat(companyRepository.existsById("comp-03")).isFalse();
        assertThat(companyRepository.findById("comp-02").orElseThrow().getProviderLogin())
                .isEqualTo("MultiMerchantSys/comp-02");
    }

    // Новый пароль к провайдеру шифруется, в журнал попадает только факт смены.
    @Test
    public void providerCredentialsChange_isEncrypted_andAuditedWithoutThePassword() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        auditLogRepository.deleteAll();

        mockMvc.perform(patch("/api/v1/companies/comp-01")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"providerLogin\": \"MultiMerchantSys/new-login\", \"providerPassword\": \"new-secret\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.providerLogin", is("MultiMerchantSys/new-login")));

        String stored = companyRepository.findById("comp-01").orElseThrow().getProviderPassword();
        assertThat(credentialCipher.decrypt(stored)).isEqualTo("new-secret");
        List<AuditLog> updates = auditLogRepository.findAll().stream()
                .filter(record -> "UPDATE".equals(record.getAction()))
                .toList();
        assertThat(updates).singleElement().satisfies(record -> {
            assertThat(record.getDetails()).contains("Provider login changed from 'MultiMerchantSys/comp-01' to 'MultiMerchantSys/new-login'");
            assertThat(record.getDetails()).contains("Provider password changed").doesNotContain("new-secret");
        });
    }

    // Пустой пароль в правке значит «не менять», а не «стереть».
    @Test
    public void emptyProviderPassword_leavesTheStoredOneAlone() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        String before = companyRepository.findById("comp-01").orElseThrow().getProviderPassword();

        mockMvc.perform(patch("/api/v1/companies/comp-01")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"Renamed LLC\", \"providerPassword\": \"\"}"))
                .andExpect(status().isOk());

        assertThat(companyRepository.findById("comp-01").orElseThrow().getProviderPassword()).isEqualTo(before);
    }

    // У терминала нет пароля: ни в ответе, ни отдельным запросом.
    @Test
    public void terminalPassword_isGone() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        int terminalId = createTerminal("Main Terminal", "comp-01", adminToken);

        String body = mockMvc.perform(get("/api/v1/terminals/" + terminalId)
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("password");
        mockMvc.perform(get("/api/v1/terminals/" + terminalId + "/password")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isNotFound());
    }

    @Test
    public void providerLogin_mustBeAMultiMerchantLogin() throws Exception {
        DirectoryTestFixtures.providerLogin(jdbcTemplate, "terminal-login", "Active", "Active", "M-1");

        mockMvc.perform(post("/api/v1/companies")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new CreateCompanyRequest("comp-01", "MilliKart LLC", "TerminalSys/terminal-login", "x", null))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("Provider login must be a multimerchant login: MultiMerchantSys/<login>")));

        assertThat(companyRepository.existsById("comp-01")).isFalse();
    }

    // По тексту отказа администратор понимает, идти к провайдеру или обновить справочник.
    @Test
    public void providerLogin_unknownInactiveOrWithoutMerchants_isRefused() throws Exception {
        DirectoryTestFixtures.providerLogin(jdbcTemplate, "blocked-login", "Blocked", "Active", "M-2");
        DirectoryTestFixtures.providerLogin(jdbcTemplate, "lonely-login", "Active", null, null);
        DirectoryTestFixtures.providerLogin(jdbcTemplate, "unlinked-login", "Active", "Blocked", "M-3");

        assertCompanyRefused("MultiMerchantSys/nobody", "is not in the synchronised list of multimerchant logins");
        assertCompanyRefused("MultiMerchantSys/blocked-login", "is not active at the provider");
        assertCompanyRefused("MultiMerchantSys/lonely-login", "has no active merchants at the provider");
        assertCompanyRefused("MultiMerchantSys/unlinked-login", "has no active merchants at the provider");
    }

    // Справочник логинов пуст: проверить логин не по чему, компания не создаётся.
    @Test
    public void emptyLoginSnapshot_refusesTheCompany() throws Exception {
        jdbcTemplate.update("DELETE FROM provider_logins");

        assertCompanyRefused("MultiMerchantSys/comp-01", "has not been synchronised yet");
    }

    // Проверяется только новый логин: пропавший у провайдера старый не мешает переименовать компанию.
    @Test
    public void loginChange_isChecked_butOtherEditsIgnoreTheSnapshot() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        jdbcTemplate.update("DELETE FROM provider_logins WHERE login = 'comp-01'");

        mockMvc.perform(patch("/api/v1/companies/comp-01")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"Renamed LLC\", \"providerLogin\": \"MultiMerchantSys/comp-01\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name", is("Renamed LLC")));
        mockMvc.perform(patch("/api/v1/companies/comp-01")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"providerLogin\": \"MultiMerchantSys/nobody\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("is not in the synchronised list")));

        assertThat(companyRepository.findById("comp-01").orElseThrow().getProviderLogin())
                .isEqualTo("MultiMerchantSys/comp-01");
    }

    // Новый логин должен подходить ко всем терминалам компании, иначе они останутся без платежей и выписки.
    @Test
    public void loginChange_toALoginWithoutTheMerchantsOfItsTerminals_isRefused() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        int terminalId = createTerminal("Shop", "comp-01", adminToken);
        String merchantRid = terminalRepository.findById(terminalId).orElseThrow().getMerchantRid();

        mockMvc.perform(patch("/api/v1/companies/comp-01")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"providerLogin\": \"MultiMerchantSys/new-login\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString(
                        "has no active link to the merchants of terminals " + terminalId + " of company comp-01")));
        assertThat(companyRepository.findById("comp-01").orElseThrow().getProviderLogin())
                .isEqualTo("MultiMerchantSys/comp-01");

        DirectoryTestFixtures.linkMerchant(jdbcTemplate, "new-login", merchantRid);
        mockMvc.perform(patch("/api/v1/companies/comp-01")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"providerLogin\": \"MultiMerchantSys/new-login\"}"))
                .andExpect(status().isOk());
        assertThat(companyRepository.findById("comp-01").orElseThrow().getProviderLogin())
                .isEqualTo("MultiMerchantSys/new-login");
    }

    // Неизвестная роль не читает даже свою компанию и терминал, отказ пишется в журнал.
    @Test
    public void anUnrecognisedRole_cannotReadItsOwnCompanyOrTerminal() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        int terminalId = createTerminal("Shop", "comp-01", adminToken);
        auditLogRepository.deleteAll();

        mockMvc.perform(get("/api/v1/terminals/" + terminalId)
                        .header(HttpHeaders.AUTHORIZATION, unknownRoleToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/companies/comp-01")
                        .header(HttpHeaders.AUTHORIZATION, unknownRoleToken))
                .andExpect(status().isForbidden());

        assertThat(auditLogRepository.findAll())
                .extracting(AuditLog::getEntityType, AuditLog::getOutcome)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("TERMINAL", AuditOutcome.DENIED),
                        org.assertj.core.groups.Tuple.tuple("COMPANY", AuditOutcome.DENIED));
    }

    // Терминал из справочника нельзя переименовать: сверка вернула бы название провайдера.
    @Test
    public void renamingAProviderTerminal_isRefused_andTheNameStays() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        int terminalId = createTerminal("Shop", "comp-01", adminToken);

        mockMvc.perform(patch("/api/v1/terminals/" + terminalId)
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new UpdateTerminalRequest("Renamed", null, null, null))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("Terminal " + terminalId
                        + " takes its name from the provider directory; rename it at the provider")));

        mockMvc.perform(get("/api/v1/terminals/" + terminalId)
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name", is("Shop")))
                .andExpect(jsonPath("$.providerLinked", is(true)));
    }

    // Устаревшая копия терминала не сохраняется: иначе она сняла бы ручную блокировку.
    @Test
    public void aStaleCopyOfATerminal_cannotOverwriteAManualBlock() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        int terminalId = createTerminal("Shop", "comp-01", adminToken);
        var stale = terminalRepository.findById(terminalId).orElseThrow();

        mockMvc.perform(patch("/api/v1/terminals/" + terminalId)
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"BLOCKED\"}"))
                .andExpect(status().isOk());

        stale.setName("Renamed from a stale copy");
        assertThrows(OptimisticLockingFailureException.class, () -> terminalRepository.save(stale));
        var stored = terminalRepository.findById(terminalId).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(TerminalStatus.BLOCKED);
        assertThat(stored.getStatusSource()).isEqualTo(TerminalStatusSource.MANUAL);
        assertThat(stored.getName()).isEqualTo("Shop");
    }

    // Полный проход сверки на базе: выключенный у провайдера терминал блокируется, в журнале запись от system.
    @Test
    public void reconciliation_blocksATerminalTheProviderDisabled_andRecordsIt() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        int terminalId = createTerminal("Shop", "comp-01", adminToken);
        String merchantRid = terminalRepository.findById(terminalId).orElseThrow().getMerchantRid();
        jdbcTemplate.update("UPDATE provider_terminals SET active = ? WHERE rid = ?", false, merchantRid);
        auditLogRepository.deleteAll();

        terminalReconciliation.reconcile();

        var stored = terminalRepository.findById(terminalId).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(TerminalStatus.BLOCKED);
        assertThat(stored.getStatusSource()).isEqualTo(TerminalStatusSource.PROVIDER);
        assertThat(auditLogRepository.findAll())
                .anySatisfy(record -> {
                    assertThat(record.getAction()).isEqualTo("BLOCK");
                    assertThat(record.getEntityId()).isEqualTo(String.valueOf(terminalId));
                    assertThat(record.getPerformedBy()).isEqualTo("system");
                });
    }

    // В списке только свободные логины, которые пройдут проверку; логин удалённой компании тоже занят.
    @Test
    public void freeProviderLogins_listOnlyLoginsThatPassTheCheck_andAreNotTaken() throws Exception {
        jdbcTemplate.update("DELETE FROM provider_logins WHERE login = 'free-login'");
        jdbcTemplate.update("INSERT INTO provider_logins (login, login_status, link_status, merchant_rid, merchant_title, synced_at) "
                + "VALUES ('free-login', 'Active', 'Active', 'M-A', 'Shop A', CURRENT_TIMESTAMP), "
                + "('free-login', 'Active', 'Active', 'M-B', 'Shop B', CURRENT_TIMESTAMP), "
                + "('free-login', 'Active', 'Blocked', 'M-C', 'Shop C', CURRENT_TIMESTAMP)");
        DirectoryTestFixtures.providerLogin(jdbcTemplate, "blocked-login", "Blocked", "Active", "M-2");
        DirectoryTestFixtures.providerLogin(jdbcTemplate, "lonely-login", "Active", null, null);
        createCompany("comp-01", "MilliKart LLC");
        createCompany("comp-02", "Deleted LLC");
        mockMvc.perform(delete("/api/v1/companies/comp-02").header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isNoContent());

        String body = mockMvc.perform(get("/api/v1/companies/provider-logins")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        List<String> logins = objectMapper.readTree(body).findValuesAsText("login");
        assertThat(logins).contains("MultiMerchantSys/free-login", "MultiMerchantSys/comp-03")
                .doesNotContain("MultiMerchantSys/comp-01", "MultiMerchantSys/comp-02",
                        "MultiMerchantSys/blocked-login", "MultiMerchantSys/lonely-login");
        JsonNode free = null;
        for (JsonNode option : objectMapper.readTree(body)) {
            if ("MultiMerchantSys/free-login".equals(option.get("login").asText())) {
                free = option;
            }
        }
        assertThat(free).isNotNull();
        assertThat(free.get("merchants").toString()).isEqualTo("[\"Shop A\",\"Shop B\"]");
    }

    @Test
    public void freeProviderLogins_areForASystemAdminOnly() throws Exception {
        mockMvc.perform(get("/api/v1/companies/provider-logins")
                        .header(HttpHeaders.AUTHORIZATION, headTokenCompany1))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/companies/provider-logins")
                        .header(HttpHeaders.AUTHORIZATION, auditorToken))
                .andExpect(status().isForbidden());
    }

    // Нельзя завести терминал, выключенный у провайдера, и терминал в удалённой компании.
    @Test
    public void createTerminal_inactiveAtTheProviderOrForADeletedCompany_isRefused() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        DirectoryTestFixtures.providerTerminal(jdbcTemplate, "RID-OFF", "Off Shop", "OF00001", false);
        DirectoryTestFixtures.linkMerchant(jdbcTemplate, "comp-01", "RID-OFF");

        mockMvc.perform(post("/api/v1/terminals")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateTerminalRequest("comp-01", "RID-OFF", null))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("Provider terminal RID-OFF is not active at the provider")));

        DirectoryTestFixtures.companyTerminal(jdbcTemplate, "comp-01", "RID-ON", "On Shop", "ON00001");
        mockMvc.perform(delete("/api/v1/companies/comp-01")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isNoContent());
        mockMvc.perform(post("/api/v1/terminals")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateTerminalRequest("comp-01", "RID-ON", null))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("Company with ID 'comp-01' not found")));
        assertThat(terminalRepository.findByMerchantRid("RID-OFF")).isEmpty();
        assertThat(terminalRepository.findByMerchantRid("RID-ON")).isEmpty();
    }

    @Test
    public void createTerminal_ofAMerchantOutsideTheCompanyLogin_isRefused() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        DirectoryTestFixtures.providerTerminal(jdbcTemplate, "RID-FOREIGN", "Foreign Shop", "FS00001");

        mockMvc.perform(post("/api/v1/terminals")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateTerminalRequest("comp-01", "RID-FOREIGN", null))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("does not belong to the multimerchant login of company comp-01")));

        assertThat(terminalRepository.findByMerchantRid("RID-FOREIGN")).isEmpty();
    }

    // Один терминал провайдера — одна компания: иначе сверка и выписка не поймут, чей он.
    @Test
    public void createTerminal_ofAMerchantAlreadyLinked_isRefusedToEveryCompany() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        createCompany("comp-02", "Second LLC");
        DirectoryTestFixtures.companyTerminal(jdbcTemplate, "comp-01", "RID-SHARED", "Shared Shop", "SH00001");
        DirectoryTestFixtures.linkMerchant(jdbcTemplate, "comp-02", "RID-SHARED");

        String created = mockMvc.perform(post("/api/v1/terminals")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateTerminalRequest("comp-01", "RID-SHARED", null))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        int terminalId = objectMapper.readTree(created).get("id").asInt();

        for (String companyId : List.of("comp-02", "comp-01")) {
            mockMvc.perform(post("/api/v1/terminals")
                            .header(HttpHeaders.AUTHORIZATION, adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(new CreateTerminalRequest(companyId, "RID-SHARED", null))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message", is("Provider terminal RID-SHARED is already linked to terminal " + terminalId)));
        }

        assertThat(terminalRepository.findAll())
                .filteredOn(terminal -> "RID-SHARED".equals(terminal.getMerchantRid()))
                .extracting(Terminal::getCompanyId)
                .containsExactly("comp-01");
    }

    // То же правило держит уникальный индекс, даже при записи в обход сервиса.
    @Test
    public void oneMerchant_cannotBeStoredOnTwoTerminals() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        int first = createTerminal("First Shop", "comp-01", adminToken);
        int second = createTerminal("Second Shop", "comp-01", adminToken);
        String firstMerchant = jdbcTemplate.queryForObject("SELECT merchant_rid FROM terminals WHERE id = ?", String.class, first);

        assertThrows(DataIntegrityViolationException.class,
                () -> jdbcTemplate.update("UPDATE terminals SET merchant_rid = ? WHERE id = ?", firstMerchant, second));
    }

    // Нельзя перенести терминал в компанию, чей логин с ним не связан: его платежи ушли бы с чужим логином.
    @Test
    public void moveTerminal_onlyToACompanyWhoseLoginKnowsItsMerchant() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        createCompany("comp-02", "Other LLC");
        int terminalId = createTerminal("Main Shop", "comp-01", adminToken);
        String merchantRid = terminalRepository.findById(terminalId).orElseThrow().getMerchantRid();

        mockMvc.perform(patch("/api/v1/terminals/" + terminalId)
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new UpdateTerminalRequest(null, "comp-02", null, null))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("not linked to the multimerchant login of that company")));
        assertThat(terminalRepository.findById(terminalId).orElseThrow().getCompanyId()).isEqualTo("comp-01");
        assertThat(terminalRepository.findById(terminalId).orElseThrow().getName()).isEqualTo("Main Shop");

        DirectoryTestFixtures.linkMerchant(jdbcTemplate, "comp-02", merchantRid);
        mockMvc.perform(patch("/api/v1/terminals/" + terminalId)
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new UpdateTerminalRequest(null, "comp-02", null, null))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.companyId", is("comp-02")));
    }

    // Терминал не из справочника перенести нельзя: его не с чем сверить. Остальные правки разрешены.
    @Test
    public void moveTerminal_withoutAProviderMerchant_isRefused_butOtherEditsAreNot() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        createCompany("comp-02", "Other LLC");
        terminalRepository.saveAndFlush(Terminal.builder()
                .id(700401).name("Manual Shop").login("manual_login")
                .companyId("comp-01").status(TerminalStatus.ACTIVE)
                .createdBy("seeder").updatedBy("seeder").build());

        mockMvc.perform(patch("/api/v1/terminals/700401")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new UpdateTerminalRequest(null, "comp-02", null, null))))
                .andExpect(status().isBadRequest());
        mockMvc.perform(patch("/api/v1/terminals/700401")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new UpdateTerminalRequest("Manual Shop 2", "comp-01", null, null))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name", is("Manual Shop 2")))
                .andExpect(jsonPath("$.providerLinked", is(false)));
        assertThat(terminalRepository.findById(700401).orElseThrow().getCompanyId()).isEqualTo("comp-01");
    }

    // В списке только активные и ещё не заведённые терминалы этой компании.
    @Test
    public void providerTerminals_forACompany_listOnlyItsFreeMerchants() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        DirectoryTestFixtures.companyTerminal(jdbcTemplate, "comp-01", "RID-FREE", "Free Shop", "FR00001");
        DirectoryTestFixtures.companyTerminal(jdbcTemplate, "comp-01", "RID-TAKEN", "Taken Shop", "TK00001");
        DirectoryTestFixtures.providerTerminal(jdbcTemplate, "RID-OFF", "Off Shop", "OF00001", false);
        DirectoryTestFixtures.linkMerchant(jdbcTemplate, "comp-01", "RID-OFF");
        DirectoryTestFixtures.providerTerminal(jdbcTemplate, "RID-FOREIGN", "Foreign Shop", "FS00001");
        mockMvc.perform(post("/api/v1/terminals")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateTerminalRequest("comp-01", "RID-TAKEN", null))))
                .andExpect(status().isCreated());

        mockMvc.perform(get("/api/v1/terminals/provider-terminals").param("companyId", "comp-01")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].rid", is("RID-FREE")))
                .andExpect(jsonPath("$[0].login", is("FR00001")))
                .andExpect(jsonPath("$[0].terminalRid", is("TID-RID-FREE")));
        mockMvc.perform(get("/api/v1/terminals/provider-terminals").param("companyId", "comp-01")
                        .header(HttpHeaders.AUTHORIZATION, headTokenCompany1))
                .andExpect(status().isForbidden());
    }

    // В удалённую компанию терминал не переносится, и её справочник не открывается.
    @Test
    public void aDeletedCompany_isNeitherAMoveTargetNorAProviderDirectory() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        createCompany("comp-02", "Other LLC");
        int terminalId = createTerminal("Main Shop", "comp-01", adminToken);
        DirectoryTestFixtures.linkMerchant(jdbcTemplate, "comp-02",
                terminalRepository.findById(terminalId).orElseThrow().getMerchantRid());
        mockMvc.perform(delete("/api/v1/companies/comp-02")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isNoContent());

        mockMvc.perform(patch("/api/v1/terminals/" + terminalId)
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new UpdateTerminalRequest(null, "comp-02", null, null))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("Company with ID 'comp-02' not found")));
        assertThat(terminalRepository.findById(terminalId).orElseThrow().getCompanyId()).isEqualTo("comp-01");

        mockMvc.perform(get("/api/v1/terminals/provider-terminals").param("companyId", "comp-02")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("Company with ID 'comp-02' not found")));
    }

    // Та же компания в запросе — не перенос: терминал удалённой компании должно быть можно заблокировать.
    @Test
    public void terminalOfADeletedCompany_isBlockedByAPatchCarryingItsOwnCompanyId() throws Exception {
        createCompany("comp-02", "Other LLC");
        int terminalId = createTerminal("Other Shop", "comp-02", adminToken);
        mockMvc.perform(delete("/api/v1/companies/comp-02")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isNoContent());
        auditLogRepository.deleteAll();

        mockMvc.perform(patch("/api/v1/terminals/" + terminalId)
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new UpdateTerminalRequest(null, "comp-02", TerminalStatus.BLOCKED, null))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("BLOCKED")))
                .andExpect(jsonPath("$.companyId", is("comp-02")));

        assertThat(terminalRepository.findById(terminalId).orElseThrow().getStatus()).isEqualTo(TerminalStatus.BLOCKED);
        List<AuditLog> updates = auditLogRepository.findAll().stream()
                .filter(record -> "UPDATE".equals(record.getAction()))
                .toList();
        assertThat(updates).singleElement()
                .satisfies(record -> assertThat(record.getDetails()).doesNotContain("CompanyId changed"));
    }

    // DMS на терминале включает и выключает только администратор.
    @Test
    public void onlyTheAdmin_allowsOrForbidsDmsLinksOnATerminal() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        int terminalId = createTerminal("Main Shop", "comp-01", adminToken);
        auditLogRepository.deleteAll();

        for (String token : new String[] {headTokenCompany1, managerTokenCompany1}) {
            patchDms(terminalId, token, false).andExpect(status().isForbidden());
        }
        patchDms(terminalId, headTokenCompany1, true)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dmsAllowed", is(true)));
        assertThat(terminalRepository.findById(terminalId).orElseThrow().isDmsAllowed()).isTrue();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE entity_id = ? AND outcome = 'DENIED' AND company_id = 'comp-01' "
                        + "AND details LIKE '%attempted to change DMS links of terminal%'",
                Integer.class, String.valueOf(terminalId))).isEqualTo(2);

        patchDms(terminalId, adminToken, false)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dmsAllowed", is(false)));
        mockMvc.perform(get("/api/v1/terminals/options").header(HttpHeaders.AUTHORIZATION, headTokenCompany1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].dmsAllowed", is(false)));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT details FROM audit_logs WHERE entity_id = ? AND action = 'UPDATE' AND outcome = 'SUCCESS'",
                String.class, String.valueOf(terminalId))).isEqualTo("DMS links changed from allowed to forbidden. ");
    }

    // Терминал можно завести сразу без DMS; без поля DMS разрешён.
    @Test
    public void aTerminalIsCreatedWithDmsAllowedUnlessTheAdminForbidsIt() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        int allowed = createTerminal("Main Shop", "comp-01", adminToken);
        assertThat(terminalRepository.findById(allowed).orElseThrow().isDmsAllowed()).isTrue();

        String rid = "RID-" + UUID.randomUUID().toString().substring(0, 8);
        DirectoryTestFixtures.companyTerminal(jdbcTemplate, "comp-01", rid, "Second Shop", "term_login");
        mockMvc.perform(post("/api/v1/terminals")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateTerminalRequest("comp-01", rid, false))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.dmsAllowed", is(false)));
    }

    private org.springframework.test.web.servlet.ResultActions patchDms(int terminalId, String token, boolean allowed)
            throws Exception {
        return mockMvc.perform(patch("/api/v1/terminals/" + terminalId)
                .header(HttpHeaders.AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(new UpdateTerminalRequest(null, null, null, allowed))));
    }

    // Повтор текущих значений в журнал не пишется.
    @Test
    public void aPatchRepeatingCurrentValues_isNotAnEvent_andOnlyRealChangesAreRecorded() throws Exception {
        createCompany("comp-02", "Other LLC");
        int terminalId = createTerminal("Other Shop", "comp-02", adminToken);
        String terminalName = terminalRepository.findById(terminalId).orElseThrow().getName();
        auditLogRepository.deleteAll();

        mockMvc.perform(patch("/api/v1/terminals/" + terminalId)
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new UpdateTerminalRequest(terminalName, "comp-02", TerminalStatus.ACTIVE, null))))
                .andExpect(status().isOk());
        mockMvc.perform(patch("/api/v1/companies/comp-02")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new UpdateCompanyRequest("Other LLC", "ACTIVE", null, null, null))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name", is("Other LLC")));
        assertThat(auditLogRepository.findAll()).isEmpty();

        mockMvc.perform(patch("/api/v1/companies/comp-02")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new UpdateCompanyRequest("Other LLC", "INACTIVE", null, null, null))))
                .andExpect(status().isOk());
        List<AuditLog> companyUpdates = auditLogRepository.findAll().stream()
                .filter(record -> "UPDATE".equals(record.getAction()))
                .toList();
        assertThat(companyUpdates).singleElement().satisfies(record -> {
            assertThat(record.getDetails()).contains("Status changed from 'ACTIVE' to 'INACTIVE'");
            assertThat(record.getDetails()).doesNotContain("Name changed");
        });
    }

    // Руководитель не читает и не меняет чужой терминал: иначе остановил бы чужие платежи или забрал выручку.
    @Test
    public void headOfAnotherCompany_cannotReadBlockRenameOrMoveATerminal() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        createCompany("comp-02", "Other LLC");
        int terminalId = createTerminal("Main Shop", "comp-01", adminToken);
        DirectoryTestFixtures.linkMerchant(jdbcTemplate, "comp-02",
                terminalRepository.findById(terminalId).orElseThrow().getMerchantRid());

        mockMvc.perform(get("/api/v1/terminals/" + terminalId)
                        .header(HttpHeaders.AUTHORIZATION, headTokenCompany2))
                .andExpect(status().isForbidden());
        for (UpdateTerminalRequest attempt : List.of(
                new UpdateTerminalRequest(null, null, TerminalStatus.BLOCKED, null),
                new UpdateTerminalRequest("Hijacked", null, null, null),
                new UpdateTerminalRequest(null, "comp-02", null, null))) {
            mockMvc.perform(patch("/api/v1/terminals/" + terminalId)
                            .header(HttpHeaders.AUTHORIZATION, headTokenCompany2)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(attempt)))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.message", is("Access denied")));
        }

        Terminal after = terminalRepository.findById(terminalId).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(TerminalStatus.ACTIVE);
        assertThat(after.getName()).isEqualTo("Main Shop");
        assertThat(after.getCompanyId()).isEqualTo("comp-01");
    }

    // Свой терминал в чужую компанию руководитель не переносит: права на неё проверяются отдельно.
    @Test
    public void head_cannotMoveOwnTerminalIntoAnotherCompany() throws Exception {
        createCompany("comp-01", "MilliKart LLC");
        createCompany("comp-02", "Other LLC");
        int terminalId = createTerminal("Main Shop", "comp-01", adminToken);
        DirectoryTestFixtures.linkMerchant(jdbcTemplate, "comp-02",
                terminalRepository.findById(terminalId).orElseThrow().getMerchantRid());

        mockMvc.perform(patch("/api/v1/terminals/" + terminalId)
                        .header(HttpHeaders.AUTHORIZATION, headTokenCompany1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new UpdateTerminalRequest(null, "comp-02", null, null))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message", is("Access denied")));

        assertThat(terminalRepository.findById(terminalId).orElseThrow().getCompanyId()).isEqualTo("comp-01");
    }

    // Компанию правит и удаляет только администратор: руководитель мог бы сменить логин к провайдеру.
    @Test
    public void onlyAdmin_editsOrDeletesACompany_evenItsOwn() throws Exception {
        createCompany("comp-01", "MilliKart LLC");

        for (String actor : List.of(headTokenCompany1, managerTokenCompany1, employeeTokenCompany1,
                auditorToken, unknownRoleToken)) {
            mockMvc.perform(patch("/api/v1/companies/comp-01")
                            .header(HttpHeaders.AUTHORIZATION, actor)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(
                                    new UpdateCompanyRequest("Renamed LLC", "INACTIVE", null, null, null))))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.message", is("Access denied: Only SYSTEM_ADMIN can update companies")));
            mockMvc.perform(delete("/api/v1/companies/comp-01")
                            .header(HttpHeaders.AUTHORIZATION, actor))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.message", is("Access denied: Only SYSTEM_ADMIN can delete companies")));
        }

        var company = companyRepository.findById("comp-01").orElseThrow();
        assertThat(company.getName()).isEqualTo("MilliKart LLC");
        assertThat(company.getStatus()).isEqualTo("ACTIVE");
    }

    // Планировщики в тестах выключены: иначе задача сработает посреди чужого теста.
    @Test
    public void noTaskRunsByTheClockInTests() {
        // Без держателя задач проверка ниже прошла бы впустую.
        java.util.Collection<ScheduledTaskHolder> holders = applicationContext.getBeansOfType(ScheduledTaskHolder.class).values();
        org.junit.jupiter.api.Assertions.assertFalse(holders.isEmpty());
        List<String> tasks = holders.stream()
                .flatMap(holder -> holder.getScheduledTasks().stream())
                .map(String::valueOf)
                .toList();
        org.junit.jupiter.api.Assertions.assertTrue(tasks.isEmpty(), "scheduled in tests: " + tasks);
    }

    private void assertCompanyRefused(String providerLogin, String reason) throws Exception {
        mockMvc.perform(post("/api/v1/companies")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new CreateCompanyRequest("comp-refused", "Refused LLC", providerLogin, "x", null))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString(reason)));
        assertThat(companyRepository.existsById("comp-refused")).as(providerLogin).isFalse();
    }

    private String providerLoginIn(String companyJson) throws Exception {
        JsonNode login = objectMapper.readTree(companyJson).path("providerLogin");
        return login.isMissingNode() || login.isNull() ? null : login.asText();
    }

    private void assignToEmployee(int terminalId) {
        jdbcTemplate.update("INSERT INTO user_terminals (user_id, terminal_id, assigned_by, assigned_at) VALUES (?, ?, ?, ?)",
                UUID.fromString(EMPLOYEE_ID), terminalId, "head@comp1.com", java.sql.Timestamp.from(java.time.Instant.now()));
    }

    private void createCompany(String id, String name) throws Exception {
        mockMvc.perform(post("/api/v1/companies")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(company(id, name))))
                .andExpect(status().isCreated());
    }

    // Терминал выбирается из справочника, поэтому сначала создаём там строку. Номер выдаёт база.
    private int createTerminal(String name, String companyId, String token) throws Exception {
        String rid = "RID-" + UUID.randomUUID().toString().substring(0, 8);
        DirectoryTestFixtures.companyTerminal(jdbcTemplate, companyId, rid, name, "term_login");
        CreateTerminalRequest request = new CreateTerminalRequest(companyId, rid, null);
        String body = mockMvc.perform(post("/api/v1/terminals")
                        .header(HttpHeaders.AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).get("id").asInt();
    }
}
