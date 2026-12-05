package az.millikart.directory.repository;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

// Строки пишет auth, таблица общая, поэтому запросы, а не сущность. Соединение — из транзакции вызывающего.
@Repository
public class EmployeeTerminalRepository {

    private final NamedParameterJdbcTemplate jdbc;

    public EmployeeTerminalRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // Только терминалы компании сотрудника: перенесённый в другую выпадает сам. Если userId не UUID, список пуст, а не
    // «все терминалы».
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

    // Терминал ушёл в другую компанию: у сотрудников прежней его забираем.
    public int dropAssignmentsOf(Integer terminalId) {
        return jdbc.update("DELETE FROM user_terminals WHERE terminal_id = :terminalId",
                new MapSqlParameterSource("terminalId", terminalId));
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
