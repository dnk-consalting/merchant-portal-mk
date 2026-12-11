package az.millikart.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.Locale;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

// Миграции auth не должны зависеть от того, какой сервис стартовал первым: база у них общая.
@DisplayName("auth migrations do not depend on service start order")
public class MigrationOrderTest {

    private static final String CHANGELOG = "db/changelog/db.changelog-master.xml";

    // База в памяти живёт, пока открыто это соединение.
    private Connection keepAlive;
    private String url;

    @BeforeEach
    void openDatabase(TestInfo testInfo) throws Exception {
        // Своя база на каждый тест.
        url = "jdbc:h2:mem:auth-migration-" + testInfo.getTestMethod().orElseThrow().getName()
                + ";MODE=PostgreSQL";
        keepAlive = DriverManager.getConnection(url, "sa", "");
    }

    @AfterEach
    void dropDatabase() throws Exception {
        keepAlive.close();
    }

    @Test
    @DisplayName("directory got there first: auth still migrates, users is created")
    void authMigrations_whenCompaniesAlreadyExists_succeed() throws Exception {
        // companies в том виде, в каком её создаёт directory.
        execute("""
                CREATE TABLE companies (
                    id varchar(255) NOT NULL,
                    name varchar(255) NOT NULL,
                    status varchar(50) NOT NULL,
                    created_by varchar(255),
                    created_at timestamp,
                    updated_by varchar(255),
                    updated_at timestamp,
                    CONSTRAINT pk_companies PRIMARY KEY (id)
                )""");

        assertDoesNotThrow(this::runAuthChangelog, "auth must not fail on a companies table it did not create");

        assertTrue(tableExists("users"), "users must be created even though companies already existed");
        assertTrue(columnExists("companies", "updated_by"), "the existing companies table must be left alone");
        assertTrue(foreignKeyExists("users", "fk_users_company"), "fk_users_company must be created");
    }

    @Test
    @DisplayName("empty database: companies and users are both created")
    void authMigrations_onEmptyDatabase_createUsersAndCompanies() throws Exception {
        runAuthChangelog();

        assertTrue(tableExists("companies"));
        assertTrue(tableExists("users"));
        assertTrue(columnExists("users", "failed_login_attempts"), "2-auth-lockout-fields must run too");
        assertTrue(foreignKeyExists("users", "fk_users_company"));
        assertFalse(tableExists("terminals"), "auth does not own terminals and must not create it");
        assertTrue(tableExists("refresh_tokens"), "3-auth-refresh-tokens must run too");
        assertTrue(indexExists("refresh_tokens", "idx_refresh_tokens_user"));
        assertTrue(indexExists("refresh_tokens", "idx_refresh_tokens_family"));
        assertTrue(foreignKeyExists("refresh_tokens", "fk_refresh_tokens_user"));
        assertTrue(columnExists("refresh_tokens", "session_started_at"), "12-auth must run too");
        assertTrue(columnExists("users", "mfa_secret"), "13-auth must run too");
        assertTrue(columnExists("users", "mfa_last_step"));
        assertTrue(tableExists("mfa_challenges"), "14-auth must run too");
        assertTrue(indexExists("mfa_challenges", "idx_mfa_challenges_user"));
        assertTrue(foreignKeyExists("mfa_challenges", "fk_mfa_challenges_user"));
        assertTrue(tableExists("mfa_backup_codes"), "15-auth must run too");
        assertTrue(indexExists("mfa_backup_codes", "idx_mfa_backup_codes_user"));
        assertTrue(foreignKeyExists("mfa_backup_codes", "fk_mfa_backup_codes_user"));
        assertTrue(tableExists("password_reset_tokens"), "16-auth must run too");
        assertTrue(indexExists("password_reset_tokens", "idx_password_reset_tokens_user"));
        assertTrue(foreignKeyExists("password_reset_tokens", "fk_password_reset_tokens_user"));
        assertTrue(tableExists("api_clients"), "17-auth must run too");
        assertTrue(indexExists("api_clients", "idx_api_clients_company"));
        assertTrue(foreignKeyExists("api_clients", "fk_api_clients_company"));
        assertTrue(tableExists("api_client_terminals"));
        assertTrue(indexExists("api_client_terminals", "idx_api_client_terminals_terminal"));
        assertTrue(foreignKeyExists("api_client_terminals", "fk_api_client_terminals_client"));
    }

    // Открытым сессиям миграция ставит время входа из issued_at, иначе NOT NULL её уронит.
    @Test
    @DisplayName("refresh tokens issued before the session start existed get their issue time as the session start")
    void sessionStart_ofTokensFromBeforeIt_isTheirIssueTime() throws Exception {
        runAuthChangelog();
        execute("ALTER TABLE refresh_tokens DROP COLUMN session_started_at");
        execute("DELETE FROM databasechangelog WHERE id = '12-auth-refresh-tokens-session-started-at'");
        // Проверяем перенос данных, пользователь для этого не нужен.
        execute("ALTER TABLE refresh_tokens DROP CONSTRAINT fk_refresh_tokens_user");
        execute("""
                INSERT INTO refresh_tokens (id, user_id, token_hash, family_id, issued_at, expires_at)
                VALUES (RANDOM_UUID(), RANDOM_UUID(), 'hash', RANDOM_UUID(),
                        TIMESTAMP '2026-10-12 09:00:00', TIMESTAMP '2026-10-12 09:20:00')""");

        runAuthChangelog();

        try (Statement statement = keepAlive.createStatement();
             ResultSet rs = statement.executeQuery("SELECT session_started_at FROM refresh_tokens")) {
            assertTrue(rs.next());
            assertEquals(Timestamp.valueOf("2026-10-12 09:00:00"), rs.getTimestamp(1));
        }
        try (ResultSet rs = metaData().getColumns(null, null, upper("refresh_tokens"), upper("session_started_at"))) {
            assertTrue(rs.next());
            assertEquals(DatabaseMetaData.columnNoNulls, rs.getInt("NULLABLE"));
        }
    }

    @Test
    @DisplayName("terminals appears later: fk_terminals_company is created on the next run, not lost")
    void terminalFk_isCreatedOnALaterRun_whenTerminalsAppears() throws Exception {
        // auth стартует первым, таблицы terminals ещё нет.
        runAuthChangelog();
        assertFalse(tableExists("terminals"));

        // Затем pbl или directory создают terminals.
        execute("""
                CREATE TABLE terminals (
                    id integer NOT NULL,
                    name varchar(255) NOT NULL,
                    login varchar(255) NOT NULL,
                    password varchar(255) NOT NULL,
                    company_id varchar(255),
                    CONSTRAINT pk_terminals PRIMARY KEY (id)
                )""");

        runAuthChangelog();

        // С onFail="MARK_RAN" внешний ключ не появился бы никогда.
        assertTrue(foreignKeyExists("terminals", "fk_terminals_company"),
                "fk_terminals_company must appear once terminals exists");
    }

    @Test
    @DisplayName("running the changelog twice changes nothing and fails nothing")
    void authMigrations_runTwice_areIdempotent() throws Exception {
        runAuthChangelog();

        assertDoesNotThrow(this::runAuthChangelog);

        assertTrue(tableExists("companies"));
        assertTrue(tableExists("users"));
        assertTrue(foreignKeyExists("users", "fk_users_company"));
        assertTrue(tableExists("refresh_tokens"));
        assertTrue(foreignKeyExists("refresh_tokens", "fk_refresh_tokens_user"));
    }

    @Test
    @DisplayName("database restored without DATABASECHANGELOG: every changeset skips cleanly")
    void authMigrations_onDatabaseWithoutChangelogTable_skipEverything() throws Exception {
        runAuthChangelog();
        execute("""
                CREATE TABLE terminals (
                    id integer NOT NULL,
                    name varchar(255) NOT NULL,
                    company_id varchar(255),
                    CONSTRAINT pk_terminals PRIMARY KEY (id)
                )""");
        runAuthChangelog();
        assertTrue(foreignKeyExists("terminals", "fk_terminals_company"));

        // База восстановлена без служебной таблицы: миграции должны понять, что всё уже создано.
        execute("DROP TABLE databasechangelog");

        assertDoesNotThrow(this::runAuthChangelog);

        assertTrue(foreignKeyExists("users", "fk_users_company"));
        assertTrue(foreignKeyExists("terminals", "fk_terminals_company"));
        assertTrue(columnExists("users", "failed_login_attempts"));
        assertTrue(tableExists("refresh_tokens"));
        assertTrue(indexExists("refresh_tokens", "idx_refresh_tokens_user"));
        assertTrue(indexExists("refresh_tokens", "idx_refresh_tokens_family"));
        assertTrue(foreignKeyExists("refresh_tokens", "fk_refresh_tokens_user"));
        assertTrue(columnExists("users", "password_change_required"));
        assertTrue(columnExists("users", "last_activity_at"));
        assertTrue(tableExists("password_history"));
        assertTrue(indexExists("password_history", "idx_password_history_user"));
        assertTrue(foreignKeyExists("password_history", "fk_password_history_user"));
        assertTrue(columnExists("refresh_tokens", "session_started_at"));
        assertTrue(columnExists("users", "mfa_enabled_at"));
        assertTrue(tableExists("mfa_challenges"));
        assertTrue(indexExists("mfa_challenges", "idx_mfa_challenges_user"));
        assertTrue(foreignKeyExists("mfa_challenges", "fk_mfa_challenges_user"));
        assertTrue(tableExists("mfa_backup_codes"));
        assertTrue(indexExists("mfa_backup_codes", "idx_mfa_backup_codes_user"));
        assertTrue(foreignKeyExists("mfa_backup_codes", "fk_mfa_backup_codes_user"));
        assertTrue(tableExists("password_reset_tokens"));
        assertTrue(indexExists("password_reset_tokens", "idx_password_reset_tokens_user"));
        assertTrue(foreignKeyExists("password_reset_tokens", "fk_password_reset_tokens_user"));
        assertTrue(tableExists("api_clients"));
        assertTrue(indexExists("api_clients", "idx_api_clients_company"));
        assertTrue(foreignKeyExists("api_clients", "fk_api_clients_company"));
        assertTrue(tableExists("api_client_terminals"));
        assertTrue(indexExists("api_client_terminals", "idx_api_client_terminals_terminal"));
        assertTrue(foreignKeyExists("api_client_terminals", "fk_api_client_terminals_client"));
    }

    private void runAuthChangelog() throws Exception {
        try (Connection connection = DriverManager.getConnection(url, "sa", "")) {
            Database database = DatabaseFactory.getInstance()
                    .findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try (Liquibase liquibase = new Liquibase(CHANGELOG, new ClassLoaderResourceAccessor(), database)) {
                liquibase.update(new Contexts(), new LabelExpression());
            }
        }
    }

    private void execute(String sql) throws Exception {
        try (Statement statement = keepAlive.createStatement()) {
            statement.execute(sql);
        }
    }

    private boolean tableExists(String table) throws Exception {
        try (ResultSet rs = metaData().getTables(null, null, upper(table), null)) {
            return rs.next();
        }
    }

    private boolean columnExists(String table, String column) throws Exception {
        try (ResultSet rs = metaData().getColumns(null, null, upper(table), upper(column))) {
            return rs.next();
        }
    }

    private boolean foreignKeyExists(String table, String constraintName) throws Exception {
        if (!tableExists(table)) {
            return false;
        }
        try (ResultSet rs = metaData().getImportedKeys(null, null, upper(table))) {
            while (rs.next()) {
                if (constraintName.equalsIgnoreCase(rs.getString("FK_NAME"))) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean indexExists(String table, String indexName) throws Exception {
        if (!tableExists(table)) {
            return false;
        }
        try (ResultSet rs = metaData().getIndexInfo(null, null, upper(table), false, false)) {
            while (rs.next()) {
                if (indexName.equalsIgnoreCase(rs.getString("INDEX_NAME"))) {
                    return true;
                }
            }
        }
        return false;
    }

    private DatabaseMetaData metaData() throws Exception {
        return keepAlive.getMetaData();
    }

    // H2 хранит имена в верхнем регистре, а метаданные сравнивают их буквально.
    private static String upper(String identifier) {
        return identifier.toUpperCase(Locale.ROOT);
    }
}
