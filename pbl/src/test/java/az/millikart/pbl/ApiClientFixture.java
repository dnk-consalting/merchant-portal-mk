package az.millikart.pbl;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

// Клиентов внешнего API заводит auth; в тестах pbl строки пишутся напрямую, в том же виде.
public final class ApiClientFixture {

    private ApiClientFixture() {
    }

    public static void clean(JdbcTemplate jdbc) {
        jdbc.update("DELETE FROM api_client_terminals");
        jdbc.update("DELETE FROM api_clients");
    }

    public static void active(JdbcTemplate jdbc, UUID id, String clientId, String companyId, boolean dmsLinksAllowed,
                              int... terminalIds) {
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("INSERT INTO api_clients (id, client_id, secret_hash, name, company_id, dms_links_allowed, status, "
                        + "created_by, created_at, secret_changed_at) VALUES (?, ?, ?, ?, ?, ?, 'ACTIVE', ?, ?, ?)",
                id, clientId, "0".repeat(64), "Client " + clientId, companyId, dmsLinksAllowed, "admin@test.com", now, now);
        for (int terminalId : terminalIds) {
            jdbc.update("INSERT INTO api_client_terminals (api_client_id, terminal_id) VALUES (?, ?)", id, terminalId);
        }
    }

    public static void revoke(JdbcTemplate jdbc, UUID id) {
        jdbc.update("UPDATE api_clients SET status = 'REVOKED', revoked_at = ? WHERE id = ?",
                Timestamp.from(Instant.now()), id);
    }

    public static void removeTerminal(JdbcTemplate jdbc, UUID id, int terminalId) {
        jdbc.update("DELETE FROM api_client_terminals WHERE api_client_id = ? AND terminal_id = ?", id, terminalId);
    }

    public static void allowDms(JdbcTemplate jdbc, UUID id, boolean allowed) {
        jdbc.update("UPDATE api_clients SET dms_links_allowed = ? WHERE id = ?", allowed, id);
    }
}
