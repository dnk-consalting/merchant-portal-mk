package az.millikart.directory.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Repository;

// Таблицу пишет только ecom, сущность для неё не заводить. Если таблицы ещё нет, ни один статус не меняется.
@Repository
public class ProviderTerminalStatusRepository {

    private static final Logger log = LoggerFactory.getLogger(ProviderTerminalStatusRepository.class);

    private static final String TABLE = "provider_terminals";

    @PersistenceContext
    private EntityManager entityManager;

    private final SharedTables sharedTables;

    public ProviderTerminalStatusRepository(SharedTables sharedTables) {
        this.sharedTables = sharedTables;
    }

    public boolean snapshotAvailable() {
        return !snapshotTableMissing();
    }

    // Нет rid в карте — «не знаем», а не «выключен». Меняет что-то только явный active = false.
    @SuppressWarnings("unchecked")
    public Map<String, Boolean> activityByRid() {
        if (snapshotTableMissing()) {
            return Map.of();
        }
        List<Object[]> rows = entityManager
                .createNativeQuery("SELECT rid, active FROM provider_terminals")
                .getResultList();

        Map<String, Boolean> activity = new HashMap<>();
        for (Object[] row : rows) {
            if (row[0] != null) {
                activity.put(String.valueOf(row[0]), Boolean.TRUE.equals(row[1]));
            }
        }
        return activity;
    }

    public record ProviderTerminalRow(String rid, String title, String login, boolean active, String terminalRid) {

        static final String TERMINAL_OWNER_PREFIX = "TerminalSys/";

        // В terminals логин с префиксом «TerminalSys/», в слепке — без него.
        public String gatewayLogin() {
            if (login == null || login.isBlank()) {
                return null;
            }
            String value = login.trim();
            return value.startsWith(TERMINAL_OWNER_PREFIX) ? value : TERMINAL_OWNER_PREFIX + value;
        }
    }

    @SuppressWarnings("unchecked")
    public Optional<ProviderTerminalRow> findByRid(String rid) {
        if (snapshotTableMissing()) {
            return Optional.empty();
        }
        List<Object[]> rows = entityManager
                .createNativeQuery("SELECT rid, title, login, active, terminal_rid FROM provider_terminals WHERE rid = :rid")
                .setParameter("rid", rid)
                .getResultList();
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(toRow(rows.getFirst()));
    }

    // Для сверки: она переносит к нам новые название, логин и номер терминала.
    @SuppressWarnings("unchecked")
    public Map<String, ProviderTerminalRow> rowsByRid() {
        if (snapshotTableMissing()) {
            return Map.of();
        }
        List<Object[]> rows = entityManager
                .createNativeQuery("SELECT rid, title, login, active, terminal_rid FROM provider_terminals")
                .getResultList();
        Map<String, ProviderTerminalRow> byRid = new HashMap<>();
        for (Object[] row : rows) {
            if (row[0] != null) {
                byRid.put(String.valueOf(row[0]), toRow(row));
            }
        }
        return byRid;
    }

    private static ProviderTerminalRow toRow(Object[] row) {
        return new ProviderTerminalRow(
                String.valueOf(row[0]),
                row[1] != null ? String.valueOf(row[1]) : null,
                row[2] != null ? String.valueOf(row[2]) : null,
                Boolean.TRUE.equals(row[3]),
                row[4] != null ? String.valueOf(row[4]) : null);
    }

    private boolean snapshotTableMissing() {
        if (!sharedTables.missing(TABLE)) {
            return false;
        }
        log.info("Table {} is absent from this database: nothing to reconcile terminal statuses "
                + "against. Expected until ecom has started once.", TABLE);
        return true;
    }
}
