package az.millikart.directory;

import az.millikart.common.testing.PostgresIntegrationTest;
import az.millikart.common.audit.AuditLog;
import az.millikart.common.audit.AuditOutcome;
import az.millikart.common.security.JwtProvider;
import az.millikart.common.security.UserPrincipal;
import az.millikart.directory.domain.Terminal;
import az.millikart.directory.domain.TerminalStatus;
import az.millikart.directory.dto.CreateTerminalRequest;
import az.millikart.directory.dto.UpdateTerminalRequest;
import az.millikart.directory.repository.CompanyRepository;
import az.millikart.directory.repository.PaymentLinkStatusRepository;
import az.millikart.directory.repository.TerminalRepository;
import az.millikart.directory.service.TerminalService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import javax.sql.DataSource;
import java.sql.Connection;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static az.millikart.directory.DirectoryTestFixtures.company;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// Блокировка терминала приостанавливает его ссылки. Нужна PostgreSQL: запрос пишет в таблицу pbl напрямую.
@PostgresIntegrationTest
public class TerminalBlockingIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private CompanyRepository companyRepository;

    @Autowired
    private TerminalRepository terminalRepository;

    @Autowired
    private AuditLogTestRepository auditLogRepository;

    @Autowired
    private TerminalService terminalService;

    @SpyBean
    private PaymentLinkStatusRepository paymentLinkStatusRepository;

    @Autowired
    private JwtProvider jwtProvider;

    @Autowired
    private ObjectMapper objectMapper;

    private String adminToken;
    private String employeeTokenCompany1;

    // Номера выдаёт база, поэтому это поля, а не константы.
    private int terminal;
    private int otherTerminal;

    // Убираем ссылки: иначе следующие тесты на этой базе не смогут удалить терминалы.
    @AfterEach
    public void removePaymentLinks() {
        jdbcTemplate.update("DELETE FROM payment_links");
    }

    @BeforeEach
    public void setup() throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            SharedDatabaseSchema.applyPblChangelog(connection);
        }
        reset(paymentLinkStatusRepository);

        jdbcTemplate.update("DELETE FROM payment_links");
        auditLogRepository.deleteAll();
        terminalRepository.deleteAll();
        companyRepository.deleteAll();
        DirectoryTestFixtures.providerLogins(jdbcTemplate, "comp-01");

        adminToken = "Bearer " + jwtProvider.generateToken("000", "admin@millikart.az", "SYSTEM_ADMIN", null);
        employeeTokenCompany1 = "Bearer " + jwtProvider.generateToken("444", "employee@comp1.com", "COMPANY_EMPLOYEE", "comp-01");

        createCompany("comp-01", "MilliKart LLC");
        terminal = createTerminal("Main Terminal");
        otherTerminal = createTerminal("Second Terminal");
    }

    @Test
    public void blockingTerminal_suspendsItsActiveLinks() throws Exception {
        UUID active = seedLink(terminal, "ACTIVE", Instant.now().plus(1, ChronoUnit.DAYS));
        UUID alsoActive = seedLink(terminal, "ACTIVE", null);

        block(terminal);

        assertThat(statusOf(active)).isEqualTo("SUSPENDED");
        assertThat(statusOf(alsoActive)).isEqualTo("SUSPENDED");
        assertThat(terminalRepository.findById(terminal).orElseThrow().getStatus())
                .isEqualTo(TerminalStatus.BLOCKED);
    }

    // Блокировка не меняет завершённые ссылки: разблокировка не знала бы, какой статус вернуть.
    @Test
    public void blockingTerminal_leavesFinishedLinksAlone() throws Exception {
        UUID expired = seedLink(terminal, "EXPIRED", Instant.now().minus(1, ChronoUnit.DAYS));
        UUID completed = seedLink(terminal, "COMPLETED", Instant.now().plus(1, ChronoUnit.DAYS));
        UUID canceled = seedLink(terminal, "CANCELED", Instant.now().plus(1, ChronoUnit.DAYS));

        block(terminal);

        assertThat(statusOf(expired)).isEqualTo("EXPIRED");
        assertThat(statusOf(completed)).isEqualTo("COMPLETED");
        assertThat(statusOf(canceled)).isEqualTo("CANCELED");
    }

    @Test
    public void blockingTerminal_leavesAnotherTerminalsLinksAlone() throws Exception {
        UUID mine = seedLink(terminal, "ACTIVE", Instant.now().plus(1, ChronoUnit.DAYS));
        UUID neighbours = seedLink(otherTerminal, "ACTIVE", Instant.now().plus(1, ChronoUnit.DAYS));

        block(terminal);

        assertThat(statusOf(mine)).isEqualTo("SUSPENDED");
        assertThat(statusOf(neighbours)).isEqualTo("ACTIVE");
    }

    @Test
    public void unblockingTerminal_reactivatesSuspendedLinks() throws Exception {
        UUID link = seedLink(terminal, "ACTIVE", Instant.now().plus(1, ChronoUnit.DAYS));
        UUID noDeadline = seedLink(terminal, "ACTIVE", null);
        block(terminal);

        unblock(terminal);

        assertThat(statusOf(link)).isEqualTo("ACTIVE");
        assertThat(statusOf(noDeadline))
                .as("a link without a deadline is payable, so it comes back too")
                .isEqualTo("ACTIVE");
    }

    // Ссылка, истёкшая за время блокировки, возвращается как EXPIRED: в ACTIVE она выглядела бы рабочей, но не
    // оплачивалась.
    @Test
    public void unblockingTerminal_expiresLinksWhoseDeadlinePassedDuringTheBlock() throws Exception {
        UUID stillGood = seedLink(terminal, "ACTIVE", Instant.now().plus(1, ChronoUnit.DAYS));
        UUID ranOut = seedLink(terminal, "ACTIVE", Instant.now().plus(1, ChronoUnit.DAYS));
        block(terminal);
        // Срок истекает во время блокировки.
        jdbcTemplate.update("UPDATE payment_links SET expires_at = ? WHERE id = ?",
                utc(Instant.now().minus(1, ChronoUnit.HOURS)), ranOut);

        unblock(terminal);

        assertThat(statusOf(stillGood)).isEqualTo("ACTIVE");
        assertThat(statusOf(ranOut)).isEqualTo("EXPIRED");
    }

    @Test
    public void settingTheSameStatus_doesNotTouchLinks() throws Exception {
        UUID link = seedLink(terminal, "ACTIVE", Instant.now().plus(1, ChronoUnit.DAYS));

        // Повтор статуса ACTIVE ничего не меняет.
        mockMvc.perform(patch("/api/v1/terminals/" + terminal)
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new UpdateTerminalRequest(null, null, TerminalStatus.ACTIVE, null))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("ACTIVE")));

        assertThat(statusOf(link)).isEqualTo("ACTIVE");

        block(terminal);
        assertThat(statusOf(link)).isEqualTo("SUSPENDED");

        // Повтор BLOCKED не приостанавливает ссылки заново: их мог изменить кто-то другой.
        jdbcTemplate.update("UPDATE payment_links SET status = 'CANCELED' WHERE id = ?", link);
        mockMvc.perform(patch("/api/v1/terminals/" + terminal)
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new UpdateTerminalRequest(null, null, TerminalStatus.BLOCKED, null))))
                .andExpect(status().isOk());

        assertThat(statusOf(link)).isEqualTo("CANCELED");
    }

    // Не обновились ссылки — откатывается и блокировка: иначе терминал заблокирован, а ссылки оплачиваются.
    @Test
    public void failureToSuspendLinks_rollsBackTheBlockItself() throws Exception {
        UUID link = seedLink(terminal, "ACTIVE", Instant.now().plus(1, ChronoUnit.DAYS));
        doThrow(new DataAccessResourceFailureException("links are unreachable"))
                .when(paymentLinkStatusRepository).suspendActiveLinks(anyInt());

        assertThatThrownBy(() -> terminalService.updateTerminal(terminal,
                new UpdateTerminalRequest(null, null, TerminalStatus.BLOCKED, null),
                adminPrincipal()))
                .isInstanceOf(DataAccessResourceFailureException.class);

        assertThat(terminalRepository.findById(terminal).orElseThrow().getStatus())
                .as("a terminal must never be blocked while its links stay payable")
                .isEqualTo(TerminalStatus.ACTIVE);
        assertThat(statusOf(link)).isEqualTo("ACTIVE");
    }

    // В журнале видно, сколько ссылок изменилось.

    @Test
    public void blockingAndUnblocking_areRecordedWithTheLinkCounts() throws Exception {
        seedLink(terminal, "ACTIVE", Instant.now().plus(1, ChronoUnit.DAYS));
        seedLink(terminal, "ACTIVE", Instant.now().plus(1, ChronoUnit.DAYS));
        auditLogRepository.deleteAll();

        block(terminal);

        AuditLog blocked = auditRecord("BLOCK");
        assertThat(blocked.getOutcome()).isEqualTo(AuditOutcome.SUCCESS);
        assertThat(blocked.getEntityId()).isEqualTo(String.valueOf(terminal));
        assertThat(blocked.getDetails())
                .as("the number of links is the only trace the bulk change happened")
                .contains("suspended 2 links");

        unblock(terminal);

        assertThat(auditRecord("UNBLOCK").getDetails()).contains("resumed 2 links", "expired 0 links");
    }

    // Смена статуса ссылки поднимает её версию: иначе pbl сохранит старую копию и вернёт прежний статус.
    @Test
    public void everyStatusMoveOfALink_bumpsItsVersion() throws Exception {
        UUID stillGood = seedLink(terminal, "ACTIVE", Instant.now().plus(1, ChronoUnit.DAYS));
        UUID ranOut = seedLink(terminal, "ACTIVE", Instant.now().plus(1, ChronoUnit.DAYS));
        UUID untouched = seedLink(otherTerminal, "ACTIVE", Instant.now().plus(1, ChronoUnit.DAYS));

        block(terminal);
        assertThat(versionOf(stillGood)).isEqualTo(1L);
        assertThat(versionOf(ranOut)).isEqualTo(1L);
        jdbcTemplate.update("UPDATE payment_links SET expires_at = ? WHERE id = ?",
                utc(Instant.now().minus(1, ChronoUnit.HOURS)), ranOut);

        unblock(terminal);

        assertThat(statusOf(stillGood)).isEqualTo("ACTIVE");
        assertThat(versionOf(stillGood)).isEqualTo(2L);
        assertThat(statusOf(ranOut)).isEqualTo("EXPIRED");
        assertThat(versionOf(ranOut)).isEqualTo(2L);
        assertThat(versionOf(untouched)).as("a link that did not move keeps its version").isZero();
    }

    // Блокировать терминал может только роль с правом на запись.

    @Test
    public void blockingTerminal_asEmployee_isRefusedAndChangesNothing() throws Exception {
        UUID link = seedLink(terminal, "ACTIVE", Instant.now().plus(1, ChronoUnit.DAYS));

        mockMvc.perform(patch("/api/v1/terminals/" + terminal)
                        .header(HttpHeaders.AUTHORIZATION, employeeTokenCompany1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new UpdateTerminalRequest(null, null, TerminalStatus.BLOCKED, null))))
                .andExpect(status().isForbidden());

        assertThat(terminalRepository.findById(terminal).orElseThrow().getStatus())
                .isEqualTo(TerminalStatus.ACTIVE);
        assertThat(statusOf(link)).isEqualTo("ACTIVE");
    }

    private UserPrincipal adminPrincipal() {
        return new UserPrincipal("000", "admin@millikart.az", "SYSTEM_ADMIN", null);
    }

    private void block(int terminalId) throws Exception {
        setStatus(terminalId, TerminalStatus.BLOCKED);
    }

    private void unblock(int terminalId) throws Exception {
        setStatus(terminalId, TerminalStatus.ACTIVE);
    }

    private void setStatus(int terminalId, TerminalStatus status) throws Exception {
        mockMvc.perform(patch("/api/v1/terminals/" + terminalId)
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new UpdateTerminalRequest(null, null, status, null))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is(status.name())));
    }

    private AuditLog auditRecord(String action) {
        List<AuditLog> records = auditLogRepository.findAll().stream()
                .filter(record -> action.equals(record.getAction()))
                .toList();
        assertThat(records).as("expected exactly one %s record", action).hasSize(1);
        return records.getFirst();
    }

    // Через SQL: сущности PaymentLink в этом модуле нет.
    private UUID seedLink(int terminalId, String status, Instant expiresAt) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                        INSERT INTO payment_links
                            (id, version, provider_reference, merchant_order_id, terminal_id, amount,
                             currency, payment_type, usage_type, current_payments_count, status,
                             expires_at, created_at)
                        VALUES (?, 0, ?, ?, ?, 10.00, 'AZN', 'SMS', 'SINGLE', 0, ?, ?, ?)""",
                id, "RID-" + id.toString().substring(0, 8), "order-" + id.toString().substring(0, 8),
                terminalId, status,
                expiresAt != null ? utc(expiresAt) : null,
                utc(Instant.now()));
        return id;
    }

    private Long versionOf(UUID linkId) {
        return jdbcTemplate.queryForObject("SELECT version FROM payment_links WHERE id = ?", Long.class, linkId);
    }

    private String statusOf(UUID linkId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM payment_links WHERE id = ?", String.class, linkId);
    }

    private void createCompany(String id, String name) throws Exception {
        mockMvc.perform(post("/api/v1/companies")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(company(id, name))))
                .andExpect(status().isCreated());
    }

    // Руководитель правит терминал своей компании; переименовать можно только терминал не из справочника.
    @Test
    public void nameChange_byACompanyHead_stillGoesThrough() throws Exception {
        String headTokenCompany1 = "Bearer " + jwtProvider.generateToken(
                "111", "head@comp1.com", "COMPANY_HEAD", "comp-01");
        int manual = terminalRepository.saveAndFlush(Terminal.builder()
                .id(700501).name("Manual Terminal").login("manual_login")
                .companyId("comp-01").status(TerminalStatus.ACTIVE)
                .createdBy("seeder").updatedBy("seeder").build()).getId();

        mockMvc.perform(patch("/api/v1/terminals/{id}", manual)
                        .header(HttpHeaders.AUTHORIZATION, headTokenCompany1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Renamed Terminal\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name", is("Renamed Terminal")));
    }

    // В UTC, как пишет Hibernate: с Timestamp.from в поясе JVM просроченная ссылка снова стала бы активной.
    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    // Терминал выбирается из справочника, поэтому сначала создаём там строку.
    private int createTerminal(String name) throws Exception {
        String rid = "RID-" + UUID.randomUUID().toString().substring(0, 8);
        DirectoryTestFixtures.companyTerminal(jdbcTemplate, "comp-01", rid, name, "term_login");
        String body = mockMvc.perform(post("/api/v1/terminals")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateTerminalRequest("comp-01", rid, null))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status", is("ACTIVE")))
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).get("id").asInt();
    }
}
