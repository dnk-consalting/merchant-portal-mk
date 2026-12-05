package az.millikart.auth;

import az.millikart.common.testing.PostgresIntegrationTest;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import az.millikart.auth.domain.Company;
import az.millikart.auth.domain.User;
import az.millikart.auth.repository.CompanyRepository;
import az.millikart.auth.repository.UserRepository;
import az.millikart.common.security.JwtProvider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

// Список пользователей по страницам. Нужна PostgreSQL: у H2 другие сортировка строк и поиск.
@PostgresIntegrationTest
public class UserListPaginationTest {

    // То же значение, что UserController.MAX_PAGE_SIZE.
    private static final int MAX_PAGE_SIZE = 200;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private CompanyRepository companyRepository;

    @Autowired
    private JwtProvider jwtProvider;

    @Autowired
    private ObjectMapper objectMapper;

    private String adminToken;
    private String headTokenCompany1;
    private String employeeToken;

    @BeforeEach
    public void setup() {
        userRepository.deleteAll();
        companyRepository.deleteAll();
        companyRepository.save(Company.builder().id("comp-01").name("MilliKart LLC").status("ACTIVE").build());
        companyRepository.save(Company.builder().id("comp-02").name("Other LLC").status("ACTIVE").build());

        adminToken = "Bearer " + jwtProvider.generateToken("000", "admin@millikart.az", "SYSTEM_ADMIN", null);
        headTokenCompany1 = "Bearer " + jwtProvider.generateToken("111", "head@comp1.com", "COMPANY_HEAD", "comp-01");
        employeeToken = "Bearer " + jwtProvider.generateToken("333", "emp@comp1.com", "COMPANY_EMPLOYEE", "comp-01");
    }

    private User seed(String username, String companyId, String status) {
        return userRepository.saveAndFlush(User.builder()
                .username(username)
                .passwordHash("not-a-real-hash")
                .fullName("Seeded " + username)
                .role("COMPANY_EMPLOYEE")
                .companyId(companyId)
                .status(status)
                .build());
    }

    private JsonNode body(ResultActions actions) throws Exception {
        return objectMapper.readTree(actions.andReturn().getResponse().getContentAsString());
    }

    private List<String> usernamesOnPage(String token, int page, int size) throws Exception {
        JsonNode json = body(mockMvc.perform(get("/api/v1/users")
                        .param("page", String.valueOf(page))
                        .param("size", String.valueOf(size))
                        .header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isOk()));
        List<String> usernames = new ArrayList<>();
        json.get("content").forEach(node -> usernames.add(node.get("username").asText()));
        return usernames;
    }

    @Test
    public void pages_doNotOverlap_andTotalIsCorrect() throws Exception {
        for (int i = 0; i < 7; i++) {
            seed("user" + i + "@comp1.com", "comp-01", "ACTIVE");
        }

        mockMvc.perform(get("/api/v1/users")
                        .param("page", "0").param("size", "3")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(3)))
                .andExpect(jsonPath("$.totalElements", is(7)))
                .andExpect(jsonPath("$.totalPages", is(3)))
                .andExpect(jsonPath("$.number", is(0)))
                .andExpect(jsonPath("$.size", is(3)));

        List<String> first = usernamesOnPage(adminToken, 0, 3);
        List<String> second = usernamesOnPage(adminToken, 1, 3);
        List<String> third = usernamesOnPage(adminToken, 2, 3);

        Set<String> seen = new HashSet<>(first);
        seen.addAll(second);
        seen.addAll(third);
        Assertions.assertEquals(7, seen.size(), "every account seen exactly once across the pages");
        Assertions.assertEquals(1, third.size(), "the last page carries the remainder");
    }

    // Неверные page и size исправляются, а не дают ошибку.

    @Test
    public void sizeAboveCeiling_isClampedToCeiling() throws Exception {
        seed("only@comp1.com", "comp-01", "ACTIVE");

        mockMvc.perform(get("/api/v1/users")
                        .param("size", "5000")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.size", is(MAX_PAGE_SIZE)));
    }

    @Test
    public void negativePageAndSize_areCoerced_notRejected() throws Exception {
        seed("only@comp1.com", "comp-01", "ACTIVE");

        mockMvc.perform(get("/api/v1/users")
                        .param("page", "-4").param("size", "-1")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.number", is(0)))
                .andExpect(jsonPath("$.size", is(1)));
    }

    // Удалённых пользователей отсекает сам запрос, иначе счётчик был бы больше списка.
    @Test
    public void deletedAccounts_areAbsentFromContentAndTotal() throws Exception {
        seed("alive@comp1.com", "comp-01", "ACTIVE");
        seed("gone@comp1.com", "comp-01", "DELETED");

        mockMvc.perform(get("/api/v1/users")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.totalElements", is(1)))
                .andExpect(jsonPath("$.content[0].username", is("alive@comp1.com")));
    }

    @Test
    public void companyHead_seesOnlyOwnCompany_acrossPages() throws Exception {
        for (int i = 0; i < 4; i++) {
            seed("own" + i + "@comp1.com", "comp-01", "ACTIVE");
        }
        for (int i = 0; i < 4; i++) {
            seed("foreign" + i + "@comp2.com", "comp-02", "ACTIVE");
        }

        mockMvc.perform(get("/api/v1/users")
                        .param("size", "100")
                        .header(HttpHeaders.AUTHORIZATION, headTokenCompany1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(4)))
                .andExpect(jsonPath("$.content[0].companyId", is("comp-01")))
                .andExpect(jsonPath("$.content[3].companyId", is("comp-01")));

        // Чужих учёток нет и на остальных страницах.
        List<String> all = new ArrayList<>();
        all.addAll(usernamesOnPage(headTokenCompany1, 0, 2));
        all.addAll(usernamesOnPage(headTokenCompany1, 1, 2));
        all.addAll(usernamesOnPage(headTokenCompany1, 2, 2));
        Assertions.assertEquals(4, all.size());
        Assertions.assertTrue(all.stream().noneMatch(u -> u.contains("comp2")),
                "a COMPANY_HEAD must not see another company's accounts on any page");
    }

    @Test
    public void companyEmployee_isRefused_asBefore() throws Exception {
        seed("own@comp1.com", "comp-01", "ACTIVE");

        mockMvc.perform(get("/api/v1/users")
                        .header(HttpHeaders.AUTHORIZATION, employeeToken))
                .andExpect(status().isForbidden());
    }

    private ResultActions search(String token, String search) throws Exception {
        return mockMvc.perform(get("/api/v1/users")
                        .param("size", "10")
                        .param("search", search)
                        .header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isOk());
    }

    // Поиск находит запись не только с текущей страницы.
    @Test
    public void search_findsARecordThatIsNotOnTheFirstPage() throws Exception {
        for (int i = 0; i < 25; i++) {
            seed(String.format("acct%02d@comp1.com", i), "comp-01", "ACTIVE");
        }

        search(adminToken, "acct22")
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.totalElements", is(1)))
                .andExpect(jsonPath("$.number", is(0)))
                .andExpect(jsonPath("$.content[0].username", is("acct22@comp1.com")));
    }

    // Поиск находит «İlham»: Java и PostgreSQL по-разному переводят «İ» в нижний регистр.
    @Test
    public void search_findsAzerbaijaniCapitals() throws Exception {
        User ilham = seed("ilham@comp1.com", "comp-01", "ACTIVE");
        ilham.setFullName("İlham Əliyev");
        userRepository.saveAndFlush(ilham);
        seed("other@comp1.com", "comp-01", "ACTIVE");

        search(adminToken, "İlham")
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.content[0].username", is("ilham@comp1.com")));
    }

    @Test
    public void search_isCaseInsensitive() throws Exception {
        seed("acct22@comp1.com", "comp-01", "ACTIVE");

        search(adminToken, "ACCT22")
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.content[0].username", is("acct22@comp1.com")));
    }

    // Пустой поиск возвращает весь список.
    @Test
    public void blankSearch_isTheSameAsNoSearch() throws Exception {
        seed("one@comp1.com", "comp-01", "ACTIVE");
        seed("two@comp1.com", "comp-01", "ACTIVE");

        search(adminToken, "").andExpect(jsonPath("$.totalElements", is(2)));
        search(adminToken, "   ").andExpect(jsonPath("$.totalElements", is(2)));
    }

    // % и _ ищутся буквально: иначе «%» вернул бы всю таблицу.
    @Test
    public void percentAndUnderscore_areSearchedLiterally() throws Exception {
        userRepository.saveAndFlush(User.builder()
                .username("discount@comp1.com").passwordHash("x").fullName("100% off")
                .role("COMPANY_EMPLOYEE").companyId("comp-01").status("ACTIVE").build());
        userRepository.saveAndFlush(User.builder()
                .username("snake@comp1.com").passwordHash("x").fullName("under_score")
                .role("COMPANY_EMPLOYEE").companyId("comp-01").status("ACTIVE").build());
        seed("plain@comp1.com", "comp-01", "ACTIVE");

        search(adminToken, "%")
                .andExpect(jsonPath("$.totalElements", is(1)))
                .andExpect(jsonPath("$.content[0].username", is("discount@comp1.com")));
        search(adminToken, "r_s")
                .andExpect(jsonPath("$.totalElements", is(1)))
                .andExpect(jsonPath("$.content[0].username", is("snake@comp1.com")));
    }

    // Руководитель без компании видит пустой список: в запросе пустая companyId означает всех пользователей.
    @Test
    public void companyHeadWithoutCompany_seesNobody_notEveryone() throws Exception {
        String headWithoutCompany = "Bearer " + jwtProvider.generateToken(
                "222", "head-nocompany@millikart.az", "COMPANY_HEAD", null);
        seed("one@comp1.com", "comp-01", "ACTIVE");
        seed("two@comp2.com", "comp-02", "ACTIVE");
        // Учётка без компании: она тоже не должна попасть в список.
        seed("orphan@nowhere.com", null, "ACTIVE");

        mockMvc.perform(get("/api/v1/users")
                        .header(HttpHeaders.AUTHORIZATION, headWithoutCompany))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(0)))
                .andExpect(jsonPath("$.totalElements", is(0)));

        // Поиск и фильтр по роли это правило не обходят.
        mockMvc.perform(get("/api/v1/users")
                        .param("search", "one@comp1")
                        .header(HttpHeaders.AUTHORIZATION, headWithoutCompany))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(0)));

        mockMvc.perform(get("/api/v1/users")
                        .param("role", "COMPANY_EMPLOYEE")
                        .header(HttpHeaders.AUTHORIZATION, headWithoutCompany))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(0)));
    }

    // Поиск не выходит за пределы своей компании.
    @Test
    public void search_doesNotBypassTheCompanyScope() throws Exception {
        seed("own@comp1.com", "comp-01", "ACTIVE");
        seed("target@comp2.com", "comp-02", "ACTIVE");

        search(headTokenCompany1, "target")
                .andExpect(jsonPath("$.content", hasSize(0)))
                .andExpect(jsonPath("$.totalElements", is(0)));
    }

    // Счётчик страниц учитывает поиск.
    @Test
    public void totalElements_countsTheFilteredSet_notTheTable() throws Exception {
        for (int i = 0; i < 20; i++) {
            seed("noise" + i + "@comp1.com", "comp-01", "ACTIVE");
        }
        for (int i = 0; i < 3; i++) {
            seed("needle" + i + "@comp1.com", "comp-01", "ACTIVE");
        }

        search(adminToken, "needle")
                .andExpect(jsonPath("$.totalElements", is(3)))
                .andExpect(jsonPath("$.totalPages", is(1)));
    }

    // Поиск идёт и по названию компании, которого в строке пользователя нет.
    @Test
    public void search_findsAUserByCompanyNameAlone() throws Exception {
        seed("bob@comp2.com", "comp-02", "ACTIVE");
        seed("alice@comp1.com", "comp-01", "ACTIVE");

        // «Other» есть только в названии компании comp-02.
        search(adminToken, "Other")
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.content[0].username", is("bob@comp2.com")));
    }

    // Фильтр по роли работает на сервере, иначе найденное на другой странице пропало бы.
    @Test
    public void roleFilter_filtersOnTheServer_andIsCaseInsensitive() throws Exception {
        seed("emp@comp1.com", "comp-01", "ACTIVE");
        userRepository.saveAndFlush(User.builder()
                .username("auditor@comp1.com").passwordHash("x").fullName("The Auditor")
                .role("AUDITOR").companyId("comp-01").status("ACTIVE").build());

        mockMvc.perform(get("/api/v1/users")
                        .param("role", "auditor")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(1)))
                .andExpect(jsonPath("$.content[0].username", is("auditor@comp1.com")));
    }

    // Неизвестная роль значит «без фильтра», а не ошибка.
    @Test
    public void unknownRole_meansNoRoleFilter() throws Exception {
        seed("one@comp1.com", "comp-01", "ACTIVE");
        seed("two@comp1.com", "comp-01", "ACTIVE");

        mockMvc.perform(get("/api/v1/users")
                        .param("role", "SUPERHERO")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(2)));
    }
}
