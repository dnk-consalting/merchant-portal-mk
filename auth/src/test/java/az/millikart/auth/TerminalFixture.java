package az.millikart.auth;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.sql.DataSource;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.DirectoryResourceAccessor;
import org.springframework.jdbc.core.JdbcTemplate;

// Таблицу terminals создаёт настоящая миграция directory. Кто заводит терминалы, вызывает clean() в @AfterEach: база
// общая.
final class TerminalFixture {

    // Тесты запускаются из каталога модуля auth.
    private static final Path DIRECTORY_RESOURCES = Path.of("..", "directory", "src", "main", "resources");

    private static final Set<DataSource> MIGRATED = ConcurrentHashMap.newKeySet();

    private TerminalFixture() {
    }

    static void ensureSchema(DataSource dataSource) {
        if (MIGRATED.contains(dataSource)) {
            return;
        }
        if (!Files.isDirectory(DIRECTORY_RESOURCES)) {
            throw new IllegalStateException("directory changelog not found at " + DIRECTORY_RESOURCES.toAbsolutePath());
        }
        try (Connection connection = dataSource.getConnection()) {
            Database database = DatabaseFactory.getInstance()
                    .findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try (DirectoryResourceAccessor accessor = new DirectoryResourceAccessor(DIRECTORY_RESOURCES)) {
                Liquibase liquibase = new Liquibase("db/changelog/db.changelog-master.xml", accessor, database);
                liquibase.update(new Contexts(), new LabelExpression());
            }
        } catch (Exception e) {
            throw new IllegalStateException("the directory changelog did not apply to the auth test database", e);
        }
        MIGRATED.add(dataSource);
    }

    // Повторный вызов даёт тот же терминал. Номера компаний разнесены на сотню, чтобы дополнительные не пересеклись.
    static int terminalOf(JdbcTemplate jdbc, String companyId) {
        int id = 100_000 + Math.floorMod(companyId.hashCode(), 10_000) * 100;
        Integer existing = jdbc.queryForObject("SELECT COUNT(*) FROM terminals WHERE id = ?", Integer.class, id);
        if (existing == null || existing == 0) {
            jdbc.update("INSERT INTO terminals (id, name, login, company_id, status) VALUES (?, ?, ?, ?, 'ACTIVE')",
                    id, "Terminal of " + companyId, "TerminalSys/" + companyId, companyId);
        }
        return id;
    }

    // offset от 1 до 99, иначе номер попадёт к другой компании.
    static int extraTerminalOf(JdbcTemplate jdbc, String companyId, int offset) {
        int id = terminalOf(jdbc, companyId) + offset;
        jdbc.update("INSERT INTO terminals (id, name, login, company_id, status) VALUES (?, ?, ?, ?, 'ACTIVE')",
                id, "Terminal " + offset + " of " + companyId, "TerminalSys/" + companyId + "-" + offset, companyId);
        return id;
    }

    static void clean(JdbcTemplate jdbc) {
        jdbc.update("DELETE FROM user_terminals");
        jdbc.update("DELETE FROM terminals");
    }
}
