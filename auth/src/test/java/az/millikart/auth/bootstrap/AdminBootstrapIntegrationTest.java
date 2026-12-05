package az.millikart.auth.bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import az.millikart.auth.AuditLogTestRepository;
import az.millikart.auth.domain.User;
import az.millikart.auth.dto.ChangePasswordRequest;
import az.millikart.auth.dto.LoginRequest;
import az.millikart.auth.repository.UserRepository;
import az.millikart.common.audit.AuditLog;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

// С включённым флагом на пустой базе появляется один администратор. База своя: таблица users должна быть пустой.
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:auth-bootstrap;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "auth.bootstrap.enabled=true",
        "BOOTSTRAP_ADMIN_USERNAME=bootstrap.admin@millikart.az",
        "BOOTSTRAP_ADMIN_PASSWORD=BootstrapAdmin123!"
})
@AutoConfigureMockMvc
public class AdminBootstrapIntegrationTest {

    private static final String ADMIN_USERNAME = "bootstrap.admin@millikart.az";
    private static final String ADMIN_PASSWORD = "BootstrapAdmin123!";

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AuditLogTestRepository auditLogs;

    @Test
    @DisplayName("the migration seeds nobody; the bootstrap runner creates the single admin")
    void bootstrap_createsExactlyOneSystemAdmin() {
        List<User> users = userRepository.findAll();

        assertEquals(1, users.size(), "the changeset must not seed users of its own");
        User admin = users.getFirst();
        assertEquals(ADMIN_USERNAME, admin.getUsername());
        assertEquals("SYSTEM_ADMIN", admin.getRole());
        assertEquals("ACTIVE", admin.getStatus());
        assertNull(admin.getCompanyId());
        assertTrue(admin.getPasswordHash().startsWith("$2"), "password must be stored as a BCrypt hash");
    }

    // В записи о первом администраторе актор system, компании и пароля нет.
    @Test
    @DisplayName("the bootstrap leaves a CREATE record by system")
    void bootstrap_isRecordedAgainstTheSystem() {
        String adminId = userRepository.findByUsername(ADMIN_USERNAME).orElseThrow().getId().toString();

        List<AuditLog> records = auditLogs.findAll().stream()
                .filter(record -> "CREATE".equals(record.getAction()))
                .toList();

        assertEquals(1, records.size(), String.valueOf(records));
        AuditLog record = records.getFirst();
        assertEquals(adminId, record.getEntityId());
        assertEquals("USER", record.getEntityType());
        assertEquals("system", record.getPerformedBy());
        assertNull(record.getCompanyId());
        assertEquals("Admin bootstrap created the first SYSTEM_ADMIN " + ADMIN_USERNAME, record.getDetails());
    }

    // Пароль из переменной окружения меняют при первом входе, до этого сессии нет.
    @Test
    @DisplayName("the bootstrapped admin can actually log in, after changing the bootstrap password")
    void bootstrappedAdmin_canLogIn() throws Exception {
        LoginRequest login = new LoginRequest(ADMIN_USERNAME, ADMIN_PASSWORD);

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(login)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("SYSTEM_ADMIN"))
                .andExpect(jsonPath("$.passwordChangeRequired").value(true))
                .andExpect(jsonPath("$.token").doesNotExist());

        mockMvc.perform(post("/api/v1/auth/change-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new ChangePasswordRequest(ADMIN_USERNAME, ADMIN_PASSWORD, "ChangedAdmin123!"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("SYSTEM_ADMIN"))
                .andExpect(jsonPath("$.token").isNotEmpty());
    }
}
