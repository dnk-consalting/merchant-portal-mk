package az.millikart.auth;

import az.millikart.auth.domain.Company;
import az.millikart.auth.domain.User;
import az.millikart.auth.dto.ChangePasswordRequest;
import az.millikart.auth.dto.CreateUserRequest;
import az.millikart.auth.dto.LoginRequest;
import az.millikart.auth.dto.UpdateUserRequest;
import az.millikart.auth.repository.CompanyRepository;
import az.millikart.auth.repository.UserRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.List;
import org.springframework.context.ApplicationContext;
import org.springframework.scheduling.config.ScheduledTaskHolder;

import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
public class AuthIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private CompanyRepository companyRepository;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private ApplicationContext applicationContext;

    // Миграция администратора не создаёт, его заводит тест.
    private static final String ADMIN_PASSWORD = "AdminPassword123!";

    // Один и тот же ответ на неверный логин и неверный пароль.
    private static final String INVALID_CREDENTIALS = "Invalid username or password";

    // То же значение, что auth.login.rate-limit.max-failures.
    private static final int MAX_FAILURES_PER_ADDRESS = 10;

    private String adminToken;

    // Сотрудник заводится только с терминалом своей компании.
    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @Autowired
    private javax.sql.DataSource dataSource;

    @org.junit.jupiter.api.AfterEach
    void cleanTerminals() {
        TerminalFixture.clean(jdbcTemplate);
    }

    @BeforeEach
    public void setup() throws Exception {
        TerminalFixture.ensureSchema(dataSource);
        TerminalFixture.clean(jdbcTemplate);
        userRepository.deleteAll();
        companyRepository.deleteAll();

        Company company = Company.builder()
                .id("comp-01")
                .name("MilliKart LLC")
                .status("ACTIVE")
                .build();
        companyRepository.save(company);

        User admin = User.builder()
                .id(UUID.fromString("00000000-0000-0000-0000-000000000000"))
                .username("admin@millikart.az")
                .passwordHash(passwordEncoder.encode(ADMIN_PASSWORD))
                .fullName("System Admin")
                .role("SYSTEM_ADMIN")
                .status("ACTIVE")
                .build();
        userRepository.save(admin);

        LoginRequest loginRequest = new LoginRequest("admin@millikart.az", ADMIN_PASSWORD);
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(loginRequest)))
                .andExpect(status().isOk())
                .andReturn();

        String responseBody = result.getResponse().getContentAsString();
        adminToken = "Bearer " + objectMapper.readTree(responseBody).get("token").asText();
    }

    @Test
    public void testLogin_Success() throws Exception {
        LoginRequest loginRequest = new LoginRequest("admin@millikart.az", ADMIN_PASSWORD);
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(loginRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token", notNullValue()))
                .andExpect(jsonPath("$.role", is("SYSTEM_ADMIN")));
    }

    @Test
    public void testLogin_InvalidCredentials() throws Exception {
        LoginRequest loginRequest = new LoginRequest("admin@millikart.az", "wrongpass");
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(loginRequest)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("Invalid username or password")))
                .andExpect(jsonPath("$.code", is("INVALID_CREDENTIALS")));
    }

    @Test
    public void testLogin_InvalidEmailFormat() throws Exception {
        LoginRequest loginRequest = new LoginRequest("not-an-email-address", "HeadPassword123!");
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(loginRequest)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("Username must be a valid email address")));
    }

    @Test
    public void testUserCRUD_Success() throws Exception {
        CreateUserRequest createHead = new CreateUserRequest(
                "head@comp01.com",
                "HeadPassword123!",
                "Company Head User",
                "COMPANY_HEAD",
                "comp-01"
        , null, null);

        MvcResult createResult = mockMvc.perform(post("/api/v1/users")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(createHead)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.username", is("head@comp01.com")))
                .andExpect(jsonPath("$.role", is("COMPANY_HEAD")))
                .andExpect(jsonPath("$.companyId", is("comp-01")))
                .andReturn();

        String headIdStr = objectMapper.readTree(createResult.getResponse().getContentAsString()).get("id").asText();
        UUID headId = UUID.fromString(headIdStr);

        // Пароль задал администратор: сессию даёт только смена пароля.
        LoginRequest headLogin = new LoginRequest("head@comp01.com", "HeadPassword123!");
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(headLogin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.passwordChangeRequired", is(true)))
                .andExpect(jsonPath("$.token").value(org.hamcrest.Matchers.nullValue()));
        MvcResult loginResult = mockMvc.perform(post("/api/v1/auth/change-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new ChangePasswordRequest("head@comp01.com", "HeadPassword123!", "HeadPassword456!"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.passwordChangeRequired", is(false)))
                .andReturn();

        String headToken = "Bearer " + objectMapper.readTree(loginResult.getResponse().getContentAsString()).get("token").asText();

        CreateUserRequest createEmp = new CreateUserRequest(
                "emp@comp01.com",
                "EmployeePass123!",
                "Employee User",
                "COMPANY_EMPLOYEE",
                "comp-01"
        , List.of(TerminalFixture.terminalOf(jdbcTemplate, "comp-01")), null);

        mockMvc.perform(post("/api/v1/users")
                        .header(HttpHeaders.AUTHORIZATION, headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(createEmp)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.username", is("emp@comp01.com")))
                .andExpect(jsonPath("$.companyId", is("comp-01")));

        // Руководитель не может завести пользователя в чужой или несуществующей компании.
        CreateUserRequest createOtherCompanyEmp = new CreateUserRequest(
                "other@comp.com",
                "EmployeePass123!",
                "Other User",
                "COMPANY_EMPLOYEE",
                "comp-different"
        , null, null);

        mockMvc.perform(post("/api/v1/users")
                        .header(HttpHeaders.AUTHORIZATION, headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(createOtherCompanyEmp)))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/users")
                        .header(HttpHeaders.AUTHORIZATION, headToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(2)))
                .andExpect(jsonPath("$.totalElements", is(2)));

        UpdateUserRequest updateRequest = new UpdateUserRequest("Updated Name", null, "NewSecurePass123!", "ACTIVE", null, null, null);
        mockMvc.perform(patch("/api/v1/users/" + headId)
                        .header(HttpHeaders.AUTHORIZATION, headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(updateRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName", is("Updated Name")));

        LoginRequest updatedLogin = new LoginRequest("head@comp01.com", "NewSecurePass123!");
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(updatedLogin)))
                .andExpect(status().isOk());

        mockMvc.perform(delete("/api/v1/users/" + headId)
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/users/" + headId)
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isBadRequest());
    }

    private static final String USER_PASSWORD = "UserPassword123!";

    // Руководитель выдаёт только роли ниже своей: AUDITOR видит данные всех компаний.
    @Test
    public void companyHead_cannotGrantAuditorRole() throws Exception {
        createUser("head2@comp01.com", "COMPANY_HEAD", "comp-01");
        String headToken = login("head2@comp01.com");

        mockMvc.perform(post("/api/v1/users")
                        .header(HttpHeaders.AUTHORIZATION, headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateUserRequest(
                                "spy@comp01.com", USER_PASSWORD, "Spy", "AUDITOR", "comp-01", null, null))))
                .andExpect(status().isForbidden());
    }

    // Администратор с той же companyId руководителю не подчинён: сменив ему пароль, руководитель вошёл бы
    // администратором.
    @Test
    public void companyHead_cannotChangePasswordOfAnAdminOfHisCompany() throws Exception {
        UUID secondAdminId = createUser("admin2@millikart.az", "SYSTEM_ADMIN", "comp-01");
        createUser("head3@comp01.com", "COMPANY_HEAD", "comp-01");
        String headToken = login("head3@comp01.com");

        mockMvc.perform(patch("/api/v1/users/" + secondAdminId)
                        .header(HttpHeaders.AUTHORIZATION, headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new UpdateUserRequest(null, null, "Takeover12345!", null, null, null, null))))
                .andExpect(status().isForbidden());
    }

    // Заблокированный руководитель с живым токеном не может разблокировать сам себя.
    @Test
    public void blockedHead_cannotUnblockHimselfWithALiveToken() throws Exception {
        UUID headId = createUser("head4@comp01.com", "COMPANY_HEAD", "comp-01");
        String headToken = login("head4@comp01.com");

        mockMvc.perform(patch("/api/v1/users/" + headId)
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new UpdateUserRequest(null, null, null, "BLOCKED", null, null, null))))
                .andExpect(status().isOk());

        mockMvc.perform(patch("/api/v1/users/" + headId)
                        .header(HttpHeaders.AUTHORIZATION, headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new UpdateUserRequest(null, null, null, "ACTIVE", null, null, null))))
                .andExpect(status().isForbidden());
        Assertions.assertEquals("BLOCKED", userRepository.findById(headId).orElseThrow().getStatus());
    }

    // Администратор меняет роль и компанию пользователя одним запросом.
    @Test
    public void admin_movesAUserToAnotherCompany_andChangesTheRole() throws Exception {
        saveCompany("comp-02");
        UUID userId = createUser("wrong@comp01.com", "COMPANY_EMPLOYEE", "comp-01");

        mockMvc.perform(patch("/api/v1/users/" + userId)
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new UpdateUserRequest(null, "COMPANY_MANAGER", null, null, "comp-02", null, null))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.companyId", is("comp-02")))
                .andExpect(jsonPath("$.role", is("COMPANY_MANAGER")));

        User moved = userRepository.findById(userId).orElseThrow();
        Assertions.assertEquals("comp-02", moved.getCompanyId());
        Assertions.assertEquals("COMPANY_MANAGER", moved.getRole());
    }

    // Руководитель правит только своих людей и не может перевести их в чужую компанию.
    @Test
    public void companyHead_cannotMoveAUserToAnotherCompany() throws Exception {
        saveCompany("comp-02");
        createUser("head5@comp01.com", "COMPANY_HEAD", "comp-01");
        UUID employeeId = createUser("emp5@comp01.com", "COMPANY_EMPLOYEE", "comp-01");
        String headToken = login("head5@comp01.com");

        mockMvc.perform(patch("/api/v1/users/" + employeeId)
                        .header(HttpHeaders.AUTHORIZATION, headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new UpdateUserRequest(null, null, null, null, "comp-02", null, null))))
                .andExpect(status().isForbidden());
        Assertions.assertEquals("comp-01", userRepository.findById(employeeId).orElseThrow().getCompanyId());

        // Та же компания в запросе — не перевод.
        mockMvc.perform(patch("/api/v1/users/" + employeeId)
                        .header(HttpHeaders.AUTHORIZATION, headToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new UpdateUserRequest("Renamed", null, null, null, "comp-01", null, null))))
                .andExpect(status().isOk());
    }

    @Test
    public void movingToACompanyThatDoesNotExist_isRefused() throws Exception {
        UUID userId = createUser("emp6@comp01.com", "COMPANY_EMPLOYEE", "comp-01");

        mockMvc.perform(patch("/api/v1/users/" + userId)
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new UpdateUserRequest(null, null, null, null, "no-such-company", null, null))))
                .andExpect(status().isBadRequest());
        Assertions.assertEquals("comp-01", userRepository.findById(userId).orElseThrow().getCompanyId());
    }

    // Роль компании без компании запрещена: отказ откатывает весь запрос.
    @Test
    public void aCompanyRoleCannotBeLeftWithoutACompany() throws Exception {
        UUID headId = createUser("head7@comp01.com", "COMPANY_HEAD", "comp-01");

        mockMvc.perform(patch("/api/v1/users/" + headId)
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new UpdateUserRequest("Should Not Stick", null, null, null, "", null, null))))
                .andExpect(status().isBadRequest());
        User untouched = userRepository.findById(headId).orElseThrow();
        Assertions.assertEquals("comp-01", untouched.getCompanyId());
        Assertions.assertEquals("Test User", untouched.getFullName(), "the whole request is rolled back");

        mockMvc.perform(patch("/api/v1/users/" + headId)
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new UpdateUserRequest(null, "AUDITOR", null, null, "", null, null))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.companyId").doesNotExist());
    }

    private void saveCompany(String id) {
        companyRepository.save(Company.builder().id(id).name("Company " + id).status("ACTIVE").build());
    }

    // Роль компании без компании нельзя и создать; администратору и аудитору компания не нужна.
    @Test
    public void createUser_withACompanyRoleButNoCompany_isRefused() throws Exception {
        for (String companyId : new String[] {null, ""}) {
            mockMvc.perform(post("/api/v1/users")
                            .header(HttpHeaders.AUTHORIZATION, adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(new CreateUserRequest(
                                    "nocompany@comp01.com", USER_PASSWORD, "No Company", "COMPANY_EMPLOYEE", companyId, null, null))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message", is("Role COMPANY_EMPLOYEE requires a company")));
        }
        Assertions.assertTrue(userRepository.findByUsername("nocompany@comp01.com").isEmpty());

        mockMvc.perform(post("/api/v1/users")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateUserRequest(
                                "auditor@millikart.az", USER_PASSWORD, "Auditor", "AUDITOR", null, null, null))))
                .andExpect(status().isCreated());
    }

    // Пустая строка вместо компании значит «без компании», а не ошибка 500.
    @Test
    public void createUser_auditorWithAnEmptyCompany_isCreatedWithoutOne() throws Exception {
        mockMvc.perform(post("/api/v1/users")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateUserRequest(
                                "auditor2@millikart.az", USER_PASSWORD, "Auditor", "AUDITOR", "", null, null))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.companyId").doesNotExist());

        Assertions.assertNull(userRepository.findByUsername("auditor2@millikart.az").orElseThrow().getCompanyId());
    }

    // Пустой пароль в правке значит «не менять», а не ошибка 400.
    @Test
    public void updateUser_withAnEmptyPassword_changesTheRestAndKeepsThePassword() throws Exception {
        UUID clerkId = createUser("clerk-empty@comp01.com", "COMPANY_EMPLOYEE", "comp-01");
        String hashBefore = userRepository.findById(clerkId).orElseThrow().getPasswordHash();

        mockMvc.perform(patch("/api/v1/users/" + clerkId)
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\": \"Renamed Clerk\", \"password\": \"\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName", is("Renamed Clerk")))
                .andExpect(jsonPath("$.passwordChangeRequired", is(false)));

        Assertions.assertEquals(hashBefore, userRepository.findById(clerkId).orElseThrow().getPasswordHash());
    }

    // Слишком длинное имя не должно давать ошибку 500 от базы.
    @Test
    public void createUser_withAFullNameLongerThanTheColumn_isABadRequest() throws Exception {
        mockMvc.perform(post("/api/v1/users")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateUserRequest(
                                "longname@comp01.com", USER_PASSWORD, "x".repeat(256), "COMPANY_EMPLOYEE", "comp-01", null, null))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("Full name must be at most 255 characters")));

        Assertions.assertTrue(userRepository.findByUsername("longname@comp01.com").isEmpty());
    }

    // Правкой ставятся только ACTIVE и BLOCKED: DELETED удалил бы пользователя в обход DELETE и журнала.
    @Test
    public void updateUser_statusIsOnlyActiveOrBlocked() throws Exception {
        UUID userId = createUser("status@comp01.com", "COMPANY_EMPLOYEE", "comp-01");

        for (String status : new String[] {"DELETED", "INACTIVE", "active", " BLOCKED"}) {
            mockMvc.perform(patch("/api/v1/users/" + userId)
                            .header(HttpHeaders.AUTHORIZATION, adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(new UpdateUserRequest(null, null, null, status, null, null, null))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message", is("User status must be ACTIVE or BLOCKED")));
        }
        Assertions.assertEquals("ACTIVE", userRepository.findById(userId).orElseThrow().getStatus());

        mockMvc.perform(patch("/api/v1/users/" + userId)
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new UpdateUserRequest(null, null, null, "BLOCKED", null, null, null))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("BLOCKED")));
    }

    // В удалённую компанию нельзя ни завести пользователя, ни перевести.
    @Test
    public void aDeletedCompany_takesNoNewOrMovedUsers() throws Exception {
        companyRepository.save(Company.builder().id("comp-gone").name("Gone LLC").status("DELETED").build());
        UUID userId = createUser("mover@comp01.com", "COMPANY_EMPLOYEE", "comp-01");

        mockMvc.perform(post("/api/v1/users")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateUserRequest(
                                "newcomer@gone.com", USER_PASSWORD, "Newcomer", "COMPANY_EMPLOYEE", "comp-gone", null, null))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("Company not found")));
        Assertions.assertTrue(userRepository.findByUsername("newcomer@gone.com").isEmpty());

        mockMvc.perform(patch("/api/v1/users/" + userId)
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new UpdateUserRequest(null, null, null, null, "comp-gone", null, null))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("Company not found")));
        Assertions.assertEquals("comp-01", userRepository.findById(userId).orElseThrow().getCompanyId());
    }

    // Пользователь, который уже сменил выданный пароль.
    private UUID createUser(String username, String role, String companyId) throws Exception {
        String body = mockMvc.perform(post("/api/v1/users")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateUserRequest(
                                username, USER_PASSWORD, "Test User", role, companyId,
                                "COMPANY_EMPLOYEE".equals(role)
                                        ? List.of(TerminalFixture.terminalOf(jdbcTemplate, companyId)) : null, null))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(objectMapper.readTree(body).get("id").asText());
        User user = userRepository.findById(id).orElseThrow();
        user.setPasswordChangeRequired(false);
        userRepository.save(user);
        return id;
    }

    private String login(String username) throws Exception {
        String body = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new LoginRequest(username, USER_PASSWORD))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return "Bearer " + objectMapper.readTree(body).get("token").asText();
    }

    // Без верного пароля о блокировке не сообщаем: это выдало бы, что учётка существует.
    @Test
    public void testAccountLockout_After6FailedAttempts() throws Exception {
        LoginRequest invalidLogin = new LoginRequest("admin@millikart.az", "WrongPass123!");

        for (int i = 1; i <= 6; i++) {
            mockMvc.perform(post("/api/v1/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(invalidLogin)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message", is(INVALID_CREDENTIALS)))
                    .andExpect(jsonPath("$.code", is("INVALID_CREDENTIALS")));
        }

        // Блокировка на 30 минут (PCI DSS 8.3.4).
        User locked = userRepository.findByUsername("admin@millikart.az").orElseThrow();
        Assertions.assertEquals(6, locked.getFailedLoginAttempts());
        Assertions.assertNotNull(locked.getLockoutUntil(), "the 6th failure must set a lockout");
        Assertions.assertTrue(locked.getLockoutUntil().isAfter(Instant.now().plus(25, ChronoUnit.MINUTES)),
                "the lockout must last about 30 minutes");

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalidLogin)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is(INVALID_CREDENTIALS)))
                .andExpect(jsonPath("$.code", is("INVALID_CREDENTIALS")));

        // Новая попытка не продлевает блокировку.
        Assertions.assertEquals(locked.getLockoutUntil(),
                userRepository.findByUsername("admin@millikart.az").orElseThrow().getLockoutUntil(),
                "attempts made while locked out must not re-arm the lockout");
    }

    // У каждого теста свой адрес, иначе лимит попыток общий. 127.0.0.1 не брать: это доверенный прокси.

    // По ответу нельзя отличить неизвестный логин от неверного пароля.
    @Test
    @DisplayName("13. an unknown username and a wrong password answer identically")
    public void unknownUsernameAndWrongPassword_answerIdentically() throws Exception {
        ObjectNode unknownUser = errorBody(login("nobody@millikart.az", "WrongPass123!", "203.0.113.13"));
        ObjectNode wrongPassword = errorBody(login("admin@millikart.az", "WrongPass123!", "203.0.113.13"));

        Assertions.assertEquals(unknownUser, wrongPassword,
                "the two answers differ, so the endpoint says which of our merchants have accounts");
        Assertions.assertEquals(INVALID_CREDENTIALS, unknownUser.get("message").asText());
    }

    @Test
    @DisplayName("14. a blocked account with a wrong password gets the same anonymous refusal")
    public void blockedAccount_withAWrongPassword_getsTheGeneralRefusal() throws Exception {
        seedUser("blocked@comp01.com", "BlockedPass123!", "BLOCKED");

        MvcResult result = login("blocked@comp01.com", "WrongPass123!", "203.0.113.14")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is(INVALID_CREDENTIALS)))
                .andExpect(jsonPath("$.code", is("INVALID_CREDENTIALS")))
                .andReturn();

        assertSaysNothingAboutTheStatus(result);
    }

    // Владельцу с верным паролем объясняем отказ, но не говорим, заблокирована учётка или удалена.
    @Test
    @DisplayName("15. a blocked account with the right password is told the account is not active, without the status")
    public void blockedAccount_withTheRightPassword_isToldItIsNotActive() throws Exception {
        seedUser("blocked@comp01.com", "BlockedPass123!", "BLOCKED");

        MvcResult result = login("blocked@comp01.com", "BlockedPass123!", "203.0.113.15")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("Account is not active. Please contact your administrator.")))
                .andExpect(jsonPath("$.code", is("ACCOUNT_NOT_ACTIVE")))
                .andReturn();

        assertSaysNothingAboutTheStatus(result);
    }

    @Test
    @DisplayName("16. an account already locked out, wrong password → the general refusal")
    public void lockedOutAccount_withAWrongPassword_getsTheGeneralRefusal() throws Exception {
        lockOut("admin@millikart.az");

        login("admin@millikart.az", "WrongPass123!", "203.0.113.16")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is(INVALID_CREDENTIALS)))
                .andExpect(jsonPath("$.code", is("INVALID_CREDENTIALS")));
    }

    // О временной блокировке узнаёт только тот, кто ввёл верный пароль.
    @Test
    @DisplayName("16b. an account already locked out, right password → told about the lockout, with the time")
    public void lockedOutAccount_withTheRightPassword_isToldAboutTheLockout() throws Exception {
        lockOut("admin@millikart.az");

        login("admin@millikart.az", ADMIN_PASSWORD, "203.0.113.16")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("Account is locked due to multiple failed login attempts.")))
                .andExpect(jsonPath("$.code", is("ACCOUNT_LOCKED")))
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.message", containsString("minutes")));
    }

    // После блокировки счёт неудач начинается заново, иначе первая опечатка снова заблокирует на 30 минут.
    @Test
    @DisplayName("16c. after the lockout has expired, a wrong password counts from one again")
    public void expiredLockout_wrongPassword_startsTheCountAfresh() throws Exception {
        expiredLockOut("admin@millikart.az");

        login("admin@millikart.az", "WrongPass123!", "203.0.113.161")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is(INVALID_CREDENTIALS)))
                .andExpect(jsonPath("$.code", is("INVALID_CREDENTIALS")));

        User user = userRepository.findByUsername("admin@millikart.az").orElseThrow();
        Assertions.assertEquals(1, user.getFailedLoginAttempts());
        Assertions.assertNull(user.getLockoutUntil(), "one typo after the lockout must not lock the account again");
    }

    @Test
    @DisplayName("16d. after the lockout has expired, the right password signs in and clears the count")
    public void expiredLockout_rightPassword_signsIn() throws Exception {
        expiredLockOut("admin@millikart.az");

        login("admin@millikart.az", ADMIN_PASSWORD, "203.0.113.162").andExpect(status().isOk());

        User user = userRepository.findByUsername("admin@millikart.az").orElseThrow();
        Assertions.assertEquals(0, user.getFailedLoginAttempts());
        Assertions.assertNull(user.getLockoutUntil());
    }

    @Test
    @DisplayName("17. past the per-address limit → 429 with Retry-After")
    public void tooManyFailures_areRefusedWith429AndRetryAfter() throws Exception {
        String clientIp = "198.51.100.17";
        for (int i = 0; i < MAX_FAILURES_PER_ADDRESS; i++) {
            login("admin@millikart.az", "WrongPass123!", clientIp).andExpect(status().isBadRequest());
        }

        login("admin@millikart.az", "WrongPass123!", clientIp)
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.message", is("Too many login attempts. Please try again later.")))
                .andExpect(jsonPath("$.code", is("TOO_MANY_ATTEMPTS")))
                .andExpect(jsonPath("$.status", is(429)));
    }

    // Лимит срабатывает до поиска пользователя: иначе логины можно было бы подбирать без ограничений.
    @Test
    @DisplayName("18. the limit also refuses attempts against usernames that do not exist")
    public void tooManyFailures_againstAnUnknownUsername_areAlsoRefused() throws Exception {
        String clientIp = "198.51.100.18";
        for (int i = 0; i < MAX_FAILURES_PER_ADDRESS; i++) {
            login("nobody" + i + "@millikart.az", "WrongPass123!", clientIp).andExpect(status().isBadRequest());
        }

        login("nobody-final@millikart.az", "WrongPass123!", clientIp)
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER));
    }

    // Поддельный X-Forwarded-For не должен обходить лимит попыток.
    @Test
    @DisplayName("19. a forged X-Forwarded-For does not buy a fresh counter")
    public void forgedForwardedForHeader_doesNotCreateANewCounter() throws Exception {
        String clientIp = "198.51.100.19";
        for (int i = 0; i < MAX_FAILURES_PER_ADDRESS; i++) {
            mockMvc.perform(post("/api/v1/auth/login")
                            .with(from(clientIp))
                            .header("X-Forwarded-For", "9.9.9." + i)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(new LoginRequest("admin@millikart.az", "WrongPass123!"))))
                    .andExpect(status().isBadRequest());
        }

        mockMvc.perform(post("/api/v1/auth/login")
                        .with(from(clientIp))
                        .header("X-Forwarded-For", "9.9.9.250")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new LoginRequest("admin@millikart.az", "WrongPass123!"))))
                .andExpect(status().isTooManyRequests());
    }

    // Вход снимает с адреса только свои опечатки. Чужие логины здесь несуществующие, чтобы не мешала блокировка
    // учётки.
    @Test
    @DisplayName("20. a successful login takes back only its own failures from the address")
    public void successfulLogin_clearsOnlyItsOwnFailuresFromTheAddress() throws Exception {
        String clientIp = "198.51.100.20";
        for (int i = 0; i < MAX_FAILURES_PER_ADDRESS - 2; i++) {
            login("nobody" + i + "@millikart.az", "WrongPass123!", clientIp).andExpect(status().isBadRequest());
        }
        login("admin@millikart.az", "WrongPass123!", clientIp).andExpect(status().isBadRequest());

        login("admin@millikart.az", ADMIN_PASSWORD, clientIp).andExpect(status().isOk());

        // Свой вход не обнуляет весь адрес: две неудачи ещё проходят, третья получает 429.
        login("nobody-a@millikart.az", "WrongPass123!", clientIp).andExpect(status().isBadRequest());
        login("nobody-b@millikart.az", "WrongPass123!", clientIp).andExpect(status().isBadRequest());
        login("nobody-c@millikart.az", "WrongPass123!", clientIp).andExpect(status().isTooManyRequests());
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
        Assertions.assertTrue(tasks.isEmpty(), "scheduled in tests: " + tasks);
    }

    private ResultActions login(String username, String password, String clientIp) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/login")
                .with(from(clientIp))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(new LoginRequest(username, password))));
    }

    // Адрес задаём явно: 127.0.0.1 по умолчанию — доверенный прокси.
    private static RequestPostProcessor from(String clientIp) {
        return request -> {
            request.setRemoteAddr(clientIp);
            return request;
        };
    }

    private void seedUser(String username, String password, String status) {
        userRepository.save(User.builder()
                .username(username)
                .passwordHash(passwordEncoder.encode(password))
                .fullName("Fixture User")
                .role("COMPANY_EMPLOYEE")
                .companyId("comp-01")
                .status(status)
                .build());
    }

    // То же состояние, что после шести неудачных попыток.
    private void lockOut(String username) {
        User user = userRepository.findByUsername(username).orElseThrow();
        user.setFailedLoginAttempts(6);
        user.setLockoutUntil(Instant.now().plus(30, ChronoUnit.MINUTES));
        userRepository.save(user);
    }

    // Шесть неудач и уже истёкшая блокировка.
    private void expiredLockOut(String username) {
        User user = userRepository.findByUsername(username).orElseThrow();
        user.setFailedLoginAttempts(6);
        user.setLockoutUntil(Instant.now().minus(1, ChronoUnit.MINUTES));
        userRepository.save(user);
    }

    private ObjectNode errorBody(ResultActions result) throws Exception {
        ObjectNode body = (ObjectNode) objectMapper.readTree(result.andReturn().getResponse().getContentAsString());
        // Время ответа всегда разное, в сравнении не участвует.
        body.remove("timestamp");
        body.put("httpStatus", result.andReturn().getResponse().getStatus());
        return body;
    }

    private static void assertSaysNothingAboutTheStatus(MvcResult result) throws Exception {
        String body = result.getResponse().getContentAsString();
        Assertions.assertFalse(body.toLowerCase().contains("blocked"),
                "the answer names the account status: " + body);
    }
}
