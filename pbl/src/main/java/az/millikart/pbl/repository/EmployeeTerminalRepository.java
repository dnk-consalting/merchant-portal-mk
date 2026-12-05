package az.millikart.pbl.repository;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

// Таблицу пишет auth, поэтому запросы, а не сущность. Соединение — из текущей транзакции.
@Repository
public class EmployeeTerminalRepository {

    private final NamedParameterJdbcTemplate jdbc;

    public EmployeeTerminalRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // Терминал, ушедший в другую компанию, сотруднику не виден. Неверный userId — пустой список, а не «все».
    public Set<Integer> assignedTerminalIds(String userId, String companyId) {
        UUID id = parse(userId);
        if (id == null || companyId == null) {
            return Set.of();
        }
        return new HashSet<>(jdbc.queryForList(
                "SELECT ut.terminal_id FROM user_terminals ut JOIN terminals t ON t.id = ut.terminal_id "
                        + "WHERE ut.user_id = :userId AND t.company_id = :companyId",
                new MapSqlParameterSource().addValue("userId", id).addValue("companyId", companyId),
                Integer.class));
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
