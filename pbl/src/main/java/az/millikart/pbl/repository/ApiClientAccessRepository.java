package az.millikart.pbl.repository;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

// Таблицы пишет auth, поэтому запросы, а не сущность. Соединение — из текущей транзакции. Читать на каждом вызове:
// отзыв клиента и снятый терминал действуют сразу, а не когда истечёт токен.
@Repository
public class ApiClientAccessRepository {

    private static final String STATUS_ACTIVE = "ACTIVE";

    private final NamedParameterJdbcTemplate jdbc;

    public ApiClientAccessRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record ApiClientAccess(UUID id, String clientId, String companyId, boolean dmsLinksAllowed,
                                  Set<Integer> terminalIds) {
    }

    // Пусто — клиента нет или он отозван. Терминал, ушедший в другую компанию, в список не попадает. Одним запросом:
    // клиент и его терминалы.
    public Optional<ApiClientAccess> findActive(String apiClientId) {
        UUID id = parse(apiClientId);
        if (id == null) {
            return Optional.empty();
        }
        Set<Integer> terminalIds = new HashSet<>();
        String[] client = new String[2];
        boolean[] flags = new boolean[2];
        jdbc.query("SELECT c.client_id, c.company_id, c.dms_links_allowed, t.id AS terminal_id "
                        + "FROM api_clients c "
                        + "LEFT JOIN api_client_terminals act ON act.api_client_id = c.id "
                        + "LEFT JOIN terminals t ON t.id = act.terminal_id AND t.company_id = c.company_id "
                        + "WHERE c.id = :id AND c.status = :status",
                new MapSqlParameterSource().addValue("id", id).addValue("status", STATUS_ACTIVE),
                rs -> {
                    flags[0] = true;
                    client[0] = rs.getString("client_id");
                    client[1] = rs.getString("company_id");
                    flags[1] = rs.getBoolean("dms_links_allowed");
                    int terminalId = rs.getInt("terminal_id");
                    if (!rs.wasNull()) {
                        terminalIds.add(terminalId);
                    }
                });
        if (!flags[0]) {
            return Optional.empty();
        }
        return Optional.of(new ApiClientAccess(id, client[0], client[1], flags[1], Set.copyOf(terminalIds)));
    }

    // Только терминалы: для ворот доступа сервиса. Отозванный клиент и чужая компания — пустой список, а не «все».
    public Set<Integer> assignedTerminalIds(String apiClientId, String companyId) {
        if (companyId == null) {
            return Set.of();
        }
        return findActive(apiClientId)
                .filter(access -> companyId.equals(access.companyId()))
                .map(ApiClientAccess::terminalIds)
                .orElse(Set.of());
    }

    private static UUID parse(String value) {
        if (value == null) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
