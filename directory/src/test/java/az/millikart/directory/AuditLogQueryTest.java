package az.millikart.directory;

import az.millikart.common.testing.PostgresIntegrationTest;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import az.millikart.common.security.JwtProvider;
import az.millikart.common.audit.AuditLog;
import az.millikart.common.audit.AuditLogRepository;
import az.millikart.directory.repository.CompanyRepository;
import az.millikart.directory.repository.TerminalRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

// Чтение журнала: фильтры, страницы и права по компании. Нужна PostgreSQL: у H2 другие сортировка, поиск и время.
@PostgresIntegrationTest
public class AuditLogQueryTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AuditLogTestRepository auditLogRepository;

    @Autowired
    private CompanyRepository companyRepository;

    @Autowired
    private TerminalRepository terminalRepository;

    @Autowired
    private JwtProvider jwtProvider;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    // Репозиторий записи, которым пользуется приложение.
    @Autowired
    private AuditLogRepository journal;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private String adminToken;
    private String auditorToken;
    private String headTokenCompany1;
    private String headTokenCompany2;

    @BeforeEach
    public void setup() {
        auditLogRepository.deleteAll();
        terminalRepository.deleteAll();
        companyRepository.deleteAll();

        adminToken = "Bearer " + jwtProvider.generateToken("000", "admin@millikart.az", "SYSTEM_ADMIN", null);
        auditorToken = "Bearer " + jwtProvider.generateToken("555", "auditor@millikart.az", "AUDITOR", null);
        headTokenCompany1 = "Bearer " + jwtProvider.generateToken("111", "head@comp1.com", "COMPANY_HEAD", "comp-01");
        headTokenCompany2 = "Bearer " + jwtProvider.generateToken("222", "head@comp2.com", "COMPANY_HEAD", "comp-02");
    }

    // Пауза нужна, чтобы время записей различалось и порядок был однозначным.
    private AuditLog seed(String entityType, String entityId, String action, String companyId) {
        AuditLog saved = auditLogRepository.saveAndFlush(AuditLog.builder()
                .entityType(entityType)
                .entityId(entityId)
                .action(action)
                .performedBy("seeder@test")
                .companyId(companyId)
                .build());
        try {
            Thread.sleep(2);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return saved;
    }

    // save с существующим id не должен переписать запись журнала.
    @Test
    public void savingARecordWithAnExistingId_neverRewritesTheJournal() {
        AuditLog original = seed("TERMINAL", "42", "CREATE", "comp-01");
        AuditLog forged = AuditLog.builder()
                .entityType("TERMINAL").entityId("42").action("CREATE")
                .performedBy("forger@test").companyId("comp-01").details("forged")
                .build();
        // Билдер id не задаёт, поэтому ставим его через рефлексию.
        ReflectionTestUtils.setField(forged, "id", original.getId());

        try {
            journal.save(forged);
        } catch (RuntimeException refused) {
            // Отказ Hibernate тоже подходит: запись цела.
        }

        assertThat(jdbcTemplate.queryForMap("SELECT performed_by, details FROM audit_logs WHERE id = ?", original.getId()))
                .containsEntry("performed_by", "seeder@test")
                .containsEntry("details", null);
    }

    // Изменение загруженной записи не уходит в базу.
    @Test
    public void aLoadedRecordChangedInMemory_isNotWrittenBack() {
        AuditLog original = seed("TERMINAL", "43", "CREATE", "comp-01");

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            AuditLog loaded = auditLogRepository.findById(original.getId()).orElseThrow();
            ReflectionTestUtils.setField(loaded, "performedBy", "rewriter@test");
        });

        assertThat(jdbcTemplate.queryForObject(
                "SELECT performed_by FROM audit_logs WHERE id = ?", String.class, original.getId()))
                .isEqualTo("seeder@test");
    }

    @Test
    public void entityFilter_forCompanyHead_matchesFormerInMemoryFiltering() throws Exception {
        seed("TERMINAL", "777", "CREATE", "comp-01");
        seed("TERMINAL", "777", "UPDATE", "comp-01");
        seed("TERMINAL", "888", "CREATE", "comp-01");
        seed("COMPANY", "comp-01", "CREATE", "comp-01");
        seed("TERMINAL", "777", "CREATE", "comp-02");

        // Фильтр не зависит от регистра.
        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("entityType", "terminal")
                        .param("entityId", "777")
                        .header(HttpHeaders.AUTHORIZATION, headTokenCompany1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", Matchers.hasSize(2)))
                .andExpect(jsonPath("$.totalElements", Matchers.is(2)))
                .andExpect(jsonPath("$.content[0].companyId", Matchers.is("comp-01")))
                .andExpect(jsonPath("$.content[1].companyId", Matchers.is("comp-01")))
                .andExpect(jsonPath("$.content[0].action", Matchers.is("UPDATE")))
                .andExpect(jsonPath("$.content[1].action", Matchers.is("CREATE")));
    }

    // Чужие записи не видны даже при точном совпадении entityId.

    @Test
    public void companyHead_doesNotSeeForeignRecords_evenWithExactEntityId() throws Exception {
        seed("TERMINAL", "888", "CREATE", "comp-01");

        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("entityType", "TERMINAL")
                        .param("entityId", "888")
                        .header(HttpHeaders.AUTHORIZATION, headTokenCompany2))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", Matchers.hasSize(0)))
                .andExpect(jsonPath("$.totalElements", Matchers.is(0)));
    }

    @Test
    public void pagination_pagesAreDisjoint_andTotalsAreCorrect() throws Exception {
        for (int i = 0; i < 25; i++) {
            seed("TERMINAL", String.valueOf(1000 + i), "CREATE", "comp-01");
        }

        Set<String> firstPageIds = contentIds(page(0, 10));
        Set<String> secondPageIds = contentIds(page(1, 10));

        assertThat(firstPageIds).hasSize(10);
        assertThat(secondPageIds).hasSize(10);
        assertThat(firstPageIds).doesNotContainAnyElementsOf(secondPageIds);

        JsonNode firstPage = page(0, 10);
        assertThat(firstPage.get("totalElements").asLong()).isEqualTo(25);
        assertThat(firstPage.get("totalPages").asInt()).isEqualTo(3);
        assertThat(firstPage.get("number").asInt()).isEqualTo(0);
        assertThat(firstPage.get("size").asInt()).isEqualTo(10);
    }

    @Test
    public void order_isNewestFirst() throws Exception {
        seed("TERMINAL", "oldest", "CREATE", "comp-01");
        seed("TERMINAL", "middle", "CREATE", "comp-01");
        seed("TERMINAL", "newest", "CREATE", "comp-01");

        JsonNode content = page(0, 20).get("content");
        assertThat(content.get(0).get("entityId").asText()).isEqualTo("newest");
        assertThat(content.get(1).get("entityId").asText()).isEqualTo("middle");
        assertThat(content.get(2).get("entityId").asText()).isEqualTo("oldest");

        List<Instant> createdAts = new ArrayList<>();
        content.forEach(node -> createdAts.add(Instant.parse(node.get("createdAt").asText())));
        for (int i = 1; i < createdAts.size(); i++) {
            assertThat(createdAts.get(i - 1)).isAfterOrEqualTo(createdAts.get(i));
        }
    }

    // Неверные page и size исправляются, а не дают 500; огромный size загрузил бы в память весь журнал.
    @Test
    public void pagingParameters_areClamped_notRejectedWithAnError() throws Exception {
        for (int i = 0; i < 3; i++) {
            seed("TERMINAL", String.valueOf(2000 + i), "CREATE", "comp-01");
        }

        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("page", "-5")
                        .param("size", "0")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.number", Matchers.is(0)))
                .andExpect(jsonPath("$.size", Matchers.is(1)));

        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("size", "2000000000")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.size", Matchers.is(200)));
    }

    @Test
    public void auditor_seesRecordsOfAllCompanies() throws Exception {
        seed("TERMINAL", "111", "CREATE", "comp-01");
        seed("TERMINAL", "222", "CREATE", "comp-02");
        seed("COMPANY", "comp-03", "CREATE", null);

        mockMvc.perform(get("/api/v1/audit-logs")
                        .header(HttpHeaders.AUTHORIZATION, auditorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", Matchers.hasSize(3)))
                .andExpect(jsonPath("$.totalElements", Matchers.is(3)));
    }

    // entityType и entityId фильтруют и по отдельности.
    @Test
    public void entityTypeAlone_andEntityIdAlone_eachFilterOnTheirOwn() throws Exception {
        seed("TERMINAL", "777", "CREATE", "comp-01");
        seed("COMPANY", "comp-01", "CREATE", "comp-01");

        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("entityType", "terminal")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", Matchers.is(1)))
                .andExpect(jsonPath("$.content[0].entityType", Matchers.is("TERMINAL")));

        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("entityId", "777")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", Matchers.is(1)))
                .andExpect(jsonPath("$.content[0].entityId", Matchers.is("777")));
    }

    // У записей бывает одинаковое время: без сортировки ещё и по id строка попадёт на две страницы или ни на одну.
    @Test
    public void equalCreatedAt_doesNotDuplicateOrLoseRowsAcrossPages() throws Exception {
        Instant sameMoment = Instant.parse("2026-08-24T10:00:00Z");
        for (int i = 0; i < 5; i++) {
            seedAt("tie-" + i, sameMoment);
        }

        Set<String> seenIds = new HashSet<>();
        int rows = 0;
        for (int p = 0; p < 3; p++) {
            JsonNode content = page(p, 2).get("content");
            rows += content.size();
            content.forEach(node -> seenIds.add(node.get("id").asText()));
        }

        assertThat(rows).as("three pages of 2+2+1").isEqualTo(5);
        assertThat(seenIds).as("every row exactly once, none twice, none lost").hasSize(5);
    }

    // Поиск по журналу тоже находит «İlham» с заглавной «İ».
    @Test
    public void search_findsAzerbaijaniCapitalsInTheDetails() throws Exception {
        seedFull("COMPANY", "c-az", "UPDATE", "comp-01", "bob@comp1.com", "Renamed to İlham Ticarət");
        seedFull("COMPANY", "c-other", "UPDATE", "comp-01", "bob@comp1.com", "Renamed to Phoenix");

        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("search", "İlham")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", Matchers.is(1)))
                .andExpect(jsonPath("$.content[0].entityId", Matchers.is("c-az")));
    }

    @Test
    public void search_matchesActorActionEntityIdAndDetails_caseInsensitively() throws Exception {
        seedFull("TERMINAL", "t-1", "CREATE", "comp-01", "alice@comp1.com", "made a terminal");
        seedFull("COMPANY", "c-1", "UPDATE", "comp-01", "bob@comp1.com", "Renamed to Phoenix");

        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("search", "ALICE")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", Matchers.is(1)))
                .andExpect(jsonPath("$.content[0].entityId", Matchers.is("t-1")));

        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("search", "phoenix")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", Matchers.is(1)))
                .andExpect(jsonPath("$.content[0].entityId", Matchers.is("c-1")));

        // Пустой поиск возвращает все записи.
        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("search", "   ")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", Matchers.is(2)));
    }

    // _ ищется буквально: «haus» по запросу h_u находиться не должен.
    @Test
    public void searchWildcards_percentAndUnderscore_areLiteral() throws Exception {
        seedFull("TERMINAL", "pct", "CREATE", "comp-01", "seeder@test", "Discount 100% applied");
        seedFull("TERMINAL", "und", "CREATE", "comp-01", "seeder@test", "with_underscore");
        seedFull("TERMINAL", "dec", "CREATE", "comp-01", "seeder@test", "haus");

        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("search", "%")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", Matchers.is(1)))
                .andExpect(jsonPath("$.content[0].entityId", Matchers.is("pct")));

        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("search", "h_u")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", Matchers.is(1)))
                .andExpect(jsonPath("$.content[0].entityId", Matchers.is("und")));
    }

    // Поиск не находит записи чужой компании.
    @Test
    public void search_doesNotBypassTheCompanyScope() throws Exception {
        seedFull("TERMINAL", "f-1", "CREATE", "comp-02", "head@comp2.com", "unique foreign words");

        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("search", "unique foreign")
                        .header(HttpHeaders.AUTHORIZATION, headTokenCompany1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", Matchers.is(0)));
    }

    @Test
    public void outcomeFilter_filters_andAnUnknownValueMeansNoFilter() throws Exception {
        seed("TERMINAL", "ok-1", "CREATE", "comp-01");
        auditLogRepository.saveAndFlush(AuditLog.builder()
                .entityType("TERMINAL").entityId("denied-1").action("READ")
                .performedBy("intruder@comp2.com").companyId("comp-01")
                .outcome(az.millikart.common.audit.AuditOutcome.DENIED).build());

        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("outcome", "denied")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", Matchers.is(1)))
                .andExpect(jsonPath("$.content[0].entityId", Matchers.is("denied-1")));

        // Неизвестное значение значит «без фильтра», а не ошибка.
        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("outcome", "WHATEVER")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", Matchers.is(2)));
    }

    // Действие ищется точно, пользователь — по части логина; «%» не должен выдать все записи.
    @Test
    public void actionAndPerformedByFilters_narrowTheJournal() throws Exception {
        seedFull("USER", "u-1", "UPDATE", "comp-01", "Head@Comp1.com", "Changed role");
        seedFull("USER", "u-2", "DELETE", "comp-01", "head@comp1.com", "Soft deleted");
        seedFull("USER", "u-3", "UPDATE", "comp-01", "manager@comp1.com", "Changed fullName");

        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("action", "update")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", Matchers.is(2)));
        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("action", "UPDATE").param("performedBy", "HEAD@comp1")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", Matchers.is(1)))
                .andExpect(jsonPath("$.content[0].entityId", Matchers.is("u-1")));
        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("performedBy", "%")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", Matchers.is(0)));
    }

    // По traceId из ответа находится запись журнала.
    @Test
    public void aRecord_carriesTheTraceIdOfItsRequest_andSearchFindsIt() throws Exception {
        String employeeToken = "Bearer " + jwtProvider.generateToken("777", "clerk@comp1.com", "COMPANY_EMPLOYEE", "comp-01");
        mockMvc.perform(get("/api/v1/audit-logs")
                        .header("X-Trace-Id", "trace-journal-42")
                        .header(HttpHeaders.AUTHORIZATION, employeeToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("search", "trace-journal-42")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", Matchers.is(1)))
                .andExpect(jsonPath("$.content[0].action", Matchers.is("LIST")))
                .andExpect(jsonPath("$.content[0].traceId", Matchers.is("trace-journal-42")));
    }

    // «Требует внимания» — неподтверждённое и признаки атаки на вход, но не обычные отказы.
    @Test
    public void attentionFilter_keepsUnresolvedAndSignInAttacks() throws Exception {
        seed("USER", "u-ok", "UPDATE", "comp-01");
        auditLogRepository.saveAndFlush(AuditLog.builder().entityType("AUTH").entityId("login-denied").action("LOGIN")
                .performedBy("x@comp1.com").outcome(az.millikart.common.audit.AuditOutcome.DENIED).build());
        auditLogRepository.saveAndFlush(AuditLog.builder().entityType("AUTH").entityId("stolen").action("TOKEN_REUSE")
                .performedBy("y@comp1.com").outcome(az.millikart.common.audit.AuditOutcome.DENIED).build());
        auditLogRepository.saveAndFlush(AuditLog.builder().entityType("TRANSACTION").entityId("money-unknown")
                .action("REFUND").performedBy("head@comp1.com").companyId("comp-01")
                .outcome(az.millikart.common.audit.AuditOutcome.UNRESOLVED).build());

        String body = mockMvc.perform(get("/api/v1/audit-logs")
                        .param("attention", "true")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", Matchers.is(2)))
                .andReturn().getResponse().getContentAsString();
        org.assertj.core.api.Assertions.assertThat(body).contains("stolen", "money-unknown").doesNotContain("login-denied", "u-ok");
    }

    // Выгрузка CSV не выходит за права роли, не запускает формулы в Excel и сама пишется в журнал.
    @Test
    public void export_isACsvOfTheScopedJournal_andIsItselfJournaled() throws Exception {
        seedFull("USER", "first", "UPDATE", "comp-01", "head@comp1.com", "Changed role; status");
        Thread.sleep(2);
        seedFull("AUTH", "second", "LOGIN", "comp-01", "=HYPERLINK(\"x\")", "Login refused");
        Thread.sleep(2);
        seedFull("USER", "foreign", "UPDATE", "comp-02", "head@comp2.com", "Changed fullName");

        MvcResult result = mockMvc.perform(get("/api/v1/audit-logs/export")
                        .header(HttpHeaders.AUTHORIZATION, headTokenCompany1))
                .andExpect(status().isOk())
                .andReturn();
        org.assertj.core.api.Assertions.assertThat(result.getResponse().getContentType()).startsWith("text/csv");
        org.assertj.core.api.Assertions.assertThat(result.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                .startsWith("attachment; filename=\"audit-log-");
        String csv = result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        String[] lines = csv.split("\r\n");
        org.assertj.core.api.Assertions.assertThat(lines[0])
                .isEqualTo("\uFEFFcreatedAt;action;outcome;performedBy;clientIp;entityType;entityId;companyId;details;traceId;id");
        org.assertj.core.api.Assertions.assertThat(lines).hasSize(3);
        org.assertj.core.api.Assertions.assertThat(lines[1]).contains(";first;").contains("\"Changed role; status\"");
        org.assertj.core.api.Assertions.assertThat(lines[2]).contains(";second;").contains(";\"'=HYPERLINK(\"\"x\"\")\";");
        org.assertj.core.api.Assertions.assertThat(csv).doesNotContain("foreign");

        org.assertj.core.api.Assertions.assertThat(jdbcTemplate.queryForObject(
                        "SELECT details FROM audit_logs WHERE action = 'EXPORT' AND performed_by = 'head@comp1.com'",
                        String.class))
                .startsWith("Exported 2 records up to ").endsWith(", filters: companyId=comp-01");
    }

    // Выгружает журнал тот, кто его читает; остальным 403 и запись об отказе.
    @Test
    public void export_isRefusedToRolesThatCannotReadTheJournal() throws Exception {
        String employeeToken = "Bearer " + jwtProvider.generateToken("777", "clerk@comp1.com", "COMPANY_EMPLOYEE", "comp-01");

        mockMvc.perform(get("/api/v1/audit-logs/export").header(HttpHeaders.AUTHORIZATION, employeeToken))
                .andExpect(status().isForbidden());

        org.assertj.core.api.Assertions.assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE action = 'EXPORT' AND outcome = 'DENIED'", Integer.class))
                .isEqualTo(1);
    }

    // Чужой companyId руководителю ничего не открывает.
    @Test
    public void companyFilter_forGlobalReadersOnly() throws Exception {
        seed("TERMINAL", "t-1", "CREATE", "comp-01");
        seed("TERMINAL", "t-2", "CREATE", "comp-02");

        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("companyId", "comp-02")
                        .header(HttpHeaders.AUTHORIZATION, auditorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", Matchers.is(1)))
                .andExpect(jsonPath("$.content[0].entityId", Matchers.is("t-2")));
        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("companyId", "comp-02")
                        .header(HttpHeaders.AUTHORIZATION, headTokenCompany1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", Matchers.is(1)))
                .andExpect(jsonPath("$.content[0].entityId", Matchers.is("t-1")));
    }

    @Test
    public void fromAndTo_filterByCreatedAt_andAcceptThePlainDateForm() throws Exception {
        seedAt("old-1", Instant.parse("2026-01-10T12:00:00Z"));
        seedAt("new-1", Instant.parse("2026-08-20T12:00:00Z"));

        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("from", "2026-05-01")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", Matchers.is(1)))
                .andExpect(jsonPath("$.content[0].entityId", Matchers.is("new-1")));

        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("to", "2026-05-01")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", Matchers.is(1)))
                .andExpect(jsonPath("$.content[0].entityId", Matchers.is("old-1")));

        // Дата без времени охватывает весь день по UTC.
        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("from", "2026-01-10").param("to", "2026-01-10")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", Matchers.is(1)))
                .andExpect(jsonPath("$.content[0].entityId", Matchers.is("old-1")));

        // Неверная дата значит «без фильтра», а не ошибка.
        mockMvc.perform(get("/api/v1/audit-logs")
                        .param("from", "not-a-date")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", Matchers.is(2)));
    }

    private void seedFull(String entityType, String entityId, String action, String companyId,
                          String performedBy, String details) {
        auditLogRepository.saveAndFlush(AuditLog.builder()
                .entityType(entityType).entityId(entityId).action(action)
                .performedBy(performedBy).companyId(companyId).details(details).build());
    }

    // Время записи задаём через SQL: @CreationTimestamp перезаписал бы его.
    private void seedAt(String entityId, Instant createdAt) {
        jdbcTemplate.update("""
                INSERT INTO audit_logs (id, entity_type, entity_id, action, performed_by, company_id, outcome, created_at)
                VALUES (?, 'TERMINAL', ?, 'CREATE', 'seeder@test', 'comp-01', 'SUCCESS', ?)
                """,
                java.util.UUID.randomUUID(), entityId,
                // В UTC, как пишет Hibernate: Timestamp.from взял бы пояс JVM.
                java.time.LocalDateTime.ofInstant(createdAt, java.time.ZoneOffset.UTC));
    }

    private JsonNode page(int page, int size) throws Exception {
        String body = mockMvc.perform(get("/api/v1/audit-logs")
                        .param("page", String.valueOf(page))
                        .param("size", String.valueOf(size))
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body);
    }

    private Set<String> contentIds(JsonNode pageNode) {
        Set<String> ids = new HashSet<>();
        pageNode.get("content").forEach(node -> ids.add(node.get("id").asText()));
        return ids;
    }
}
