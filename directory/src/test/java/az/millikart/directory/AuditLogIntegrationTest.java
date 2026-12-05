package az.millikart.directory;

import static az.millikart.directory.DirectoryTestFixtures.company;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import az.millikart.common.exception.InvalidStateException;
import az.millikart.common.security.JwtProvider;
import az.millikart.common.security.UserPrincipal;
import az.millikart.common.audit.AuditLog;
import az.millikart.common.audit.AuditOutcome;
import az.millikart.directory.dto.UpdateCompanyRequest;
import az.millikart.directory.repository.CompanyRepository;
import az.millikart.directory.repository.TerminalRepository;
import az.millikart.common.audit.AuditLogService;
import az.millikart.common.audit.AuditLogWriter;
import az.millikart.directory.service.CompanyService;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

// Журнал: успех — после коммита, отказ — даже при откате, сбой журнала не мешает операции.
@SpringBootTest
@AutoConfigureMockMvc
public class AuditLogIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private CompanyRepository companyRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TerminalRepository terminalRepository;

    // Для чтения и очистки: приложение умеет только добавлять записи.
    @Autowired
    private AuditLogTestRepository auditLogs;

    @Autowired
    private CompanyService companyService;

    @Autowired
    private AuditLogService auditLogService;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JwtProvider jwtProvider;

    @Autowired
    private ObjectMapper objectMapper;

    private String adminToken;
    private String managerTokenCompany2;
    private String employeeTokenCompany1;
    private String headTokenWithoutCompany;

    private final ListAppender<ILoggingEvent> writerLogAppender = new ListAppender<>();
    private final ListAppender<ILoggingEvent> serviceLogAppender = new ListAppender<>();

    @BeforeEach
    public void setup() {
        auditLogs.deleteAll();
        terminalRepository.deleteAll();
        companyRepository.deleteAll();
        DirectoryTestFixtures.providerLogins(jdbcTemplate, "comp-01", "comp-rb", "comp-long");

        adminToken = "Bearer " + jwtProvider.generateToken("000", "admin@millikart.az", "SYSTEM_ADMIN", null);
        managerTokenCompany2 = "Bearer " + jwtProvider.generateToken("333", "manager@comp2.com", "COMPANY_MANAGER", "comp-02");
        employeeTokenCompany1 = "Bearer " + jwtProvider.generateToken("444", "employee@comp1.com", "COMPANY_EMPLOYEE", "comp-01");
        headTokenWithoutCompany = "Bearer " + jwtProvider.generateToken("555", "head@nowhere.com", "COMPANY_HEAD", null);

        writerLogAppender.list.clear();
        writerLogAppender.start();
        writerLogger().addAppender(writerLogAppender);

        serviceLogAppender.list.clear();
        serviceLogAppender.start();
        serviceLogger().addAppender(serviceLogAppender);
    }

    @AfterEach
    public void detachAppender() {
        writerLogger().detachAppender(writerLogAppender);
        serviceLogger().detachAppender(serviceLogAppender);
    }

    private Logger writerLogger() {
        return (Logger) LoggerFactory.getLogger(AuditLogWriter.class);
    }

    private Logger serviceLogger() {
        return (Logger) LoggerFactory.getLogger(AuditLogService.class);
    }

    private UserPrincipal adminPrincipal() {
        return new UserPrincipal("000", "admin@millikart.az", "SYSTEM_ADMIN", null);
    }

    private UserPrincipal managerOfCompany2() {
        return new UserPrincipal("333", "manager@comp2.com", "COMPANY_MANAGER", "comp-02");
    }

    @Test
    public void successfulCreate_writesRecordWithSuccessOutcomeAndClientIp() throws Exception {
        createCompanyViaHttp("comp-01", "MilliKart LLC");

        List<AuditLog> records = auditLogs.findAll();
        assertThat(records).hasSize(1);
        AuditLog record = records.getFirst();
        assertThat(record.getEntityType()).isEqualTo("COMPANY");
        assertThat(record.getEntityId()).isEqualTo("comp-01");
        assertThat(record.getAction()).isEqualTo("CREATE");
        assertThat(record.getOutcome()).isEqualTo(AuditOutcome.SUCCESS);
        // Заголовка прокси нет, берём адрес соединения.
        assertThat(record.getClientIp()).isEqualTo("127.0.0.1");
    }

    // Смена статуса компании — отдельная запись BLOCK или UNBLOCK рядом с UPDATE.
    @Test
    public void companyStatusChange_isItsOwnBlockAndUnblockEvent() throws Exception {
        createCompanyViaHttp("comp-01", "MilliKart LLC");
        auditLogs.deleteAll();

        mockMvc.perform(patch("/api/v1/companies/comp-01")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new UpdateCompanyRequest(null, "INACTIVE", null, null, null))))
                .andExpect(status().isOk());

        List<AuditLog> afterBlock = auditLogs.findAll();
        assertThat(afterBlock).extracting(AuditLog::getAction).containsExactlyInAnyOrder("UPDATE", "BLOCK");
        AuditLog block = afterBlock.stream().filter(r -> "BLOCK".equals(r.getAction())).findFirst().orElseThrow();
        assertThat(block.getEntityType()).isEqualTo("COMPANY");
        assertThat(block.getEntityId()).isEqualTo("comp-01");
        assertThat(block.getOutcome()).isEqualTo(AuditOutcome.SUCCESS);
        assertThat(block.getDetails()).contains("INACTIVE", "was ACTIVE");

        auditLogs.deleteAll();
        mockMvc.perform(patch("/api/v1/companies/comp-01")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new UpdateCompanyRequest(null, "ACTIVE", null, null, null))))
                .andExpect(status().isOk());

        assertThat(auditLogs.findAll()).extracting(AuditLog::getAction)
                .containsExactlyInAnyOrder("UPDATE", "UNBLOCK");

        // Повтор того же статуса в журнал не пишется.
        auditLogs.deleteAll();
        mockMvc.perform(patch("/api/v1/companies/comp-01")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new UpdateCompanyRequest(null, "ACTIVE", null, null, null))))
                .andExpect(status().isOk());
        assertThat(auditLogs.findAll()).isEmpty();
    }

    @Test
    public void rolledBackOperation_leavesNoAuditRecord() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> {
            companyService.createCompany(company("comp-rb", "Rolled Back LLC"), adminPrincipal());
            // Событие журнала уже опубликовано, теперь откатываем операцию.
            status.setRollbackOnly();
        });

        assertThat(companyRepository.existsById("comp-rb")).as("operation must be rolled back").isFalse();
        assertThat(auditLogs.findAll())
                .as("the journal must not describe an action that did not happen")
                .isEmpty();
    }

    // Сбой самого коммита тоже не оставляет записи. Ломаем именно коммит: ошибка данных сработала бы раньше.
    @Test
    public void commitTimeFailure_afterAuditEventPublished_leavesNoAuditRecord() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            companyService.createCompany(company("comp-long", "Late Failure LLC"), adminPrincipal());
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void beforeCommit(boolean readOnly) {
                    throw new IllegalStateException("commit refused after the audit event was published");
                }
            });
        })).isInstanceOf(IllegalStateException.class);

        assertThat(companyRepository.existsById("comp-long")).as("the commit failed").isFalse();
        assertThat(auditLogs.findAll())
                .as("the journal must not describe a creation that was never committed")
                .isEmpty();
    }

    @Test
    public void deniedUpdate_isRecordedAsDenied_andOperationStaysRefused() throws Exception {
        createCompanyViaHttp("comp-01", "MilliKart LLC");
        auditLogs.deleteAll();

        mockMvc.perform(patch("/api/v1/companies/comp-01")
                        .header(HttpHeaders.AUTHORIZATION, managerTokenCompany2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new UpdateCompanyRequest("Hijacked LLC", null, null, null, null))))
                .andExpect(status().isForbidden());

        assertThat(companyRepository.findById("comp-01").orElseThrow().getName())
                .as("the refused change must not be applied")
                .isEqualTo("MilliKart LLC");

        List<AuditLog> records = auditLogs.findAll();
        assertThat(records).hasSize(1);
        AuditLog record = records.getFirst();
        assertThat(record.getOutcome()).isEqualTo(AuditOutcome.DENIED);
        assertThat(record.getEntityType()).isEqualTo("COMPANY");
        assertThat(record.getEntityId()).isEqualTo("comp-01");
        assertThat(record.getAction()).isEqualTo("UPDATE");
        assertThat(record.getPerformedBy()).isEqualTo("manager@comp2.com");
        assertThat(record.getClientIp()).isEqualTo("127.0.0.1");
    }

    // Отказ в чтении журнала пишется отдельной транзакцией: иначе запись пропала бы вместе с откатом.
    @Test
    public void deniedListByEmployee_isRecorded() throws Exception {
        mockMvc.perform(get("/api/v1/audit-logs")
                        .header(HttpHeaders.AUTHORIZATION, employeeTokenCompany1))
                .andExpect(status().isForbidden());

        List<AuditLog> records = auditLogs.findAll();
        assertThat(records).hasSize(1);
        assertThat(records.getFirst().getOutcome()).isEqualTo(AuditOutcome.DENIED);
        assertThat(records.getFirst().getEntityType()).isEqualTo("AUDIT_LOG");
        assertThat(records.getFirst().getAction()).isEqualTo("LIST");
        assertThat(records.getFirst().getPerformedBy()).isEqualTo("employee@comp1.com");
    }

    @Test
    public void deniedListByHeadWithoutCompany_isRecorded() throws Exception {
        mockMvc.perform(get("/api/v1/audit-logs")
                        .header(HttpHeaders.AUTHORIZATION, headTokenWithoutCompany))
                .andExpect(status().isForbidden());

        assertThat(auditLogs.findAll())
                .singleElement()
                .extracting(AuditLog::getOutcome)
                .isEqualTo(AuditOutcome.DENIED);
    }

    // Длинный текст обрезается: иначе запись об отказе упала бы, и любой мог бы так скрыть свои отказы.
    @Test
    public void deniedDelete_withOversizedId_stillReturns403AndIsRecorded() throws Exception {
        mockMvc.perform(delete("/api/v1/companies/{id}", "Z".repeat(5000))
                        .header(HttpHeaders.AUTHORIZATION, employeeTokenCompany1))
                .andExpect(status().isForbidden());

        List<AuditLog> records = auditLogs.findAll();
        assertThat(records).hasSize(1);
        assertThat(records.get(0).getOutcome()).isEqualTo(AuditOutcome.DENIED);
        assertThat(records.get(0).getDetails()).hasSizeLessThanOrEqualTo(4000);
        assertThat(records.get(0).getEntityId()).hasSizeLessThanOrEqualTo(255);
    }

    // Отказ пишется под компанией актора: иначе можно писать в журнал чужой компании, назвав её id.
    @Test
    public void deniedCreate_isFiledUnderActorsCompany_notTheRequestedOne() throws Exception {
        mockMvc.perform(post("/api/v1/companies")
                        .header(HttpHeaders.AUTHORIZATION, employeeTokenCompany1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                company("comp-victim", "Fabricated entry"))))
                .andExpect(status().isForbidden());

        List<AuditLog> records = auditLogs.findAll();
        assertThat(records).hasSize(1);
        assertThat(records.get(0).getCompanyId())
                .as("the record must not land in the audit view of the company named by the caller")
                .isEqualTo("comp-01");
        assertThat(records.get(0).getEntityId())
                .as("what was attempted stays visible")
                .isEqualTo("comp-victim");
    }

    // Незнакомое действие пишется в журнал с предупреждением, а не роняет операцию.
    @Test
    public void valueOutsideDictionary_isWrittenAsIs_andWarnedWithMarker() {
        assertThatCode(() -> auditLogService.logDenied("SOMETHING_ELSE", "id-1", "FROB",
                "admin@millikart.az", null, "dictionary drift"))
                .doesNotThrowAnyException();

        List<AuditLog> records = auditLogs.findAll();
        assertThat(records).hasSize(1);
        assertThat(records.getFirst().getEntityType()).isEqualTo("SOMETHING_ELSE");
        assertThat(records.getFirst().getAction()).isEqualTo("FROB");

        assertThat(serviceLogAppender.list)
                .as("both the unknown entityType and the unknown action must be reported")
                .filteredOn(event -> event.getLevel() == Level.WARN
                        && event.getFormattedMessage().contains(AuditLogService.AUDIT_OUTSIDE_DICTIONARY_MARKER))
                .anyMatch(event -> event.getFormattedMessage().contains("SOMETHING_ELSE"))
                .anyMatch(event -> event.getFormattedMessage().contains("FROB"));
    }

    @Test
    public void deniedRecord_survivesRollbackOfSurroundingTransaction() throws Exception {
        createCompanyViaHttp("comp-01", "MilliKart LLC");
        auditLogs.deleteAll();

        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> {
            assertThatThrownBy(() -> companyService.updateCompany("comp-01",
                    new UpdateCompanyRequest("Hijacked LLC", null, null, null, null), managerOfCompany2()))
                    .isInstanceOf(InvalidStateException.class);
            status.setRollbackOnly();
        });

        List<AuditLog> records = auditLogs.findAll();
        assertThat(records)
                .as("the DENIED record is written in its own transaction and must survive the rollback")
                .hasSize(1);
        assertThat(records.get(0).getOutcome()).isEqualTo(AuditOutcome.DENIED);
    }

    @Test
    public void auditWriteFailure_doesNotBreakBusinessOperation() throws Exception {
        parkAuditTable();
        try {
            mockMvc.perform(post("/api/v1/companies")
                            .header(HttpHeaders.AUTHORIZATION, adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(
                                    company("comp-01", "MilliKart LLC"))))
                    .andExpect(status().isCreated());
        } finally {
            restoreAuditTable();
        }

        assertThat(companyRepository.existsById("comp-01"))
                .as("the operation itself must have committed")
                .isTrue();
        // Запись ложится в конце запроса, о её потере сообщает AuditLogService.
        assertThat(serviceLogAppender.list)
                .as("the lost record must be reported with the monitoring marker")
                .anyMatch(event -> event.getLevel() == Level.ERROR
                        && event.getFormattedMessage().contains(AuditLogService.AUDIT_WRITE_FAILED_MARKER));
    }

    // Сбой журнала не превращает отказ 403 в ошибку 500.
    @Test
    public void auditWriteFailure_onDeniedPath_stillReturns403() throws Exception {
        parkAuditTable();
        try {
            mockMvc.perform(post("/api/v1/companies")
                            .header(HttpHeaders.AUTHORIZATION, employeeTokenCompany1)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(
                                    company("comp-01", "MilliKart LLC"))))
                    .andExpect(status().isForbidden());
        } finally {
            restoreAuditTable();
        }

        assertThat(serviceLogAppender.list)
                .as("the lost denial must be reported with the monitoring marker")
                .anyMatch(event -> event.getLevel() == Level.ERROR
                        && event.getFormattedMessage().contains(AuditLogService.AUDIT_WRITE_FAILED_MARKER));
    }

    @Test
    public void clientIp_headerFromTrustedProxy_isBelieved() throws Exception {
        // MockMvc ходит с 127.0.0.1 — это доверенный прокси, поэтому верим X-Real-IP.
        mockMvc.perform(post("/api/v1/companies")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .header("X-Real-IP", "198.51.100.7")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                company("comp-01", "MilliKart LLC"))))
                .andExpect(status().isCreated());

        assertThat(auditLogs.findAll())
                .singleElement()
                .extracting(AuditLog::getClientIp)
                .isEqualTo("198.51.100.7");
    }

    @Test
    public void clientIp_headerFromUntrustedPeer_isIgnored() throws Exception {
        mockMvc.perform(post("/api/v1/companies")
                        .with(request -> {
                            request.setRemoteAddr("203.0.113.9");
                            return request;
                        })
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .header("X-Real-IP", "198.51.100.7")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                company("comp-01", "MilliKart LLC"))))
                .andExpect(status().isCreated());

        assertThat(auditLogs.findAll())
                .singleElement()
                .extracting(AuditLog::getClientIp)
                .isEqualTo("203.0.113.9");
    }

    // Вне запроса адреса нет, и это не ошибка.

    @Test
    public void directServiceCall_outsideRequest_recordsWithoutClientIp() {
        assertThatCode(() -> companyService.createCompany(
                company("comp-01", "MilliKart LLC"), adminPrincipal()))
                .doesNotThrowAnyException();

        List<AuditLog> records = auditLogs.findAll();
        assertThat(records).hasSize(1);
        assertThat(records.get(0).getClientIp()).isNull();
        assertThat(records.get(0).getOutcome()).isEqualTo(AuditOutcome.SUCCESS);
    }

    private void createCompanyViaHttp(String id, String name) throws Exception {
        mockMvc.perform(post("/api/v1/companies")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(company(id, name))))
                .andExpect(status().isCreated());
    }

    // Переименование вместо @SpyBean: не нужен отдельный Spring-контекст.
    private void parkAuditTable() {
        jdbcTemplate.execute("ALTER TABLE audit_logs RENAME TO audit_logs_parked");
    }

    private void restoreAuditTable() {
        jdbcTemplate.execute("ALTER TABLE audit_logs_parked RENAME TO audit_logs");
    }
}
