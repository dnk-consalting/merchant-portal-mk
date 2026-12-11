package az.millikart.auth.repository;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

// Терминалы клиента внешнего API. Соединение брать из текущей транзакции, а не новое из пула.
@Repository
public class ApiClientTerminalRepository {

    private final NamedParameterJdbcTemplate jdbc;

    public ApiClientTerminalRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Integer> terminalIdsOf(UUID apiClientId) {
        return jdbc.queryForList(
                "SELECT terminal_id FROM api_client_terminals WHERE api_client_id = :id ORDER BY terminal_id",
                new MapSqlParameterSource("id", apiClientId), Integer.class);
    }

    // Один запрос на страницу. С пустой коллекцией не вызывать: IN () — ошибка SQL.
    public Map<UUID, List<Integer>> terminalIdsOf(Collection<UUID> apiClientIds) {
        Map<UUID, List<Integer>> result = new HashMap<>();
        jdbc.query("SELECT api_client_id, terminal_id FROM api_client_terminals WHERE api_client_id IN (:ids) "
                        + "ORDER BY api_client_id, terminal_id",
                new MapSqlParameterSource("ids", apiClientIds),
                rs -> {
                    UUID apiClientId = rs.getObject(1, UUID.class);
                    result.computeIfAbsent(apiClientId, key -> new ArrayList<>()).add(rs.getInt(2));
                });
        return result;
    }

    public void replace(UUID apiClientId, Collection<Integer> terminalIds) {
        jdbc.update("DELETE FROM api_client_terminals WHERE api_client_id = :id",
                new MapSqlParameterSource("id", apiClientId));
        for (Integer terminalId : terminalIds) {
            jdbc.update("INSERT INTO api_client_terminals (api_client_id, terminal_id) VALUES (:id, :terminalId)",
                    new MapSqlParameterSource().addValue("id", apiClientId).addValue("terminalId", terminalId));
        }
    }
}
