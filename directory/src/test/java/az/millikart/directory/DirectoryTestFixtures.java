package az.millikart.directory;

import az.millikart.directory.dto.CreateCompanyRequest;
import java.sql.Connection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;

final class DirectoryTestFixtures {

    // Базы, где таблицы ecom уже созданы: повторять миграцию на каждый вызов долго.
    private static final Set<DataSource> WITH_ECOM_SCHEMA = Collections.newSetFromMap(new IdentityHashMap<>());

    private DirectoryTestFixtures() {
    }

    // Таблицы создаёт настоящая миграция ecom: переименованная там колонка должна ломать тесты.
    static synchronized void ensureEcomSnapshots(JdbcTemplate jdbc) {
        DataSource dataSource = jdbc.getDataSource();
        if (WITH_ECOM_SCHEMA.contains(dataSource)) {
            return;
        }
        try (Connection connection = dataSource.getConnection()) {
            SharedDatabaseSchema.applyEcomChangelog(connection);
        } catch (Exception e) {
            throw new IllegalStateException("the ecom changelog did not apply", e);
        }
        WITH_ECOM_SCHEMA.add(dataSource);
    }

    // Компания без логина к провайдеру не создаётся. Этот логин должен быть в справочнике, его кладёт providerLogins.
    static CreateCompanyRequest company(String id, String name) {
        return new CreateCompanyRequest(id, name, "MultiMerchantSys/" + id, "secret-" + id, null);
    }

    // Каждой компании — активный логин с одним активным мерчантом.
    static void providerLogins(JdbcTemplate jdbc, String... companyIds) {
        for (String companyId : companyIds) {
            providerLogin(jdbc, companyId, "Active", "Active", "M-" + companyId);
        }
    }

    static void providerLogin(JdbcTemplate jdbc, String login, String loginStatus, String linkStatus, String merchantRid) {
        ensureEcomSnapshots(jdbc);
        jdbc.update("DELETE FROM provider_logins WHERE login = ?", login);
        jdbc.update("INSERT INTO provider_logins (login, login_status, link_status, merchant_rid, synced_at) "
                + "VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP)", login, loginStatus, linkStatus, merchantRid);
    }

    // Строка справочника: терминал заводят только из него.
    static void providerTerminal(JdbcTemplate jdbc, String rid, String title, String login) {
        providerTerminal(jdbc, rid, title, login, true);
    }

    // Номер терминала — "TID-" и код мерчанта.
    static void providerTerminal(JdbcTemplate jdbc, String rid, String title, String login, boolean active) {
        ensureEcomSnapshots(jdbc);
        jdbc.update("DELETE FROM provider_terminals WHERE rid = ?", rid);
        jdbc.update("INSERT INTO provider_terminals (rid, title, login, active, terminal_rid) VALUES (?, ?, ?, ?, ?)",
                rid, title, login, active, "TID-" + rid);
    }

    // Терминал, который эта компания может завести.
    static void companyTerminal(JdbcTemplate jdbc, String companyId, String rid, String title, String login) {
        providerTerminal(jdbc, rid, title, login);
        linkMerchant(jdbc, companyId, rid);
    }

    // Добавляет логину компании ещё одного мерчанта.
    static void linkMerchant(JdbcTemplate jdbc, String companyId, String merchantRid) {
        ensureEcomSnapshots(jdbc);
        jdbc.update("INSERT INTO provider_logins (login, login_status, link_status, merchant_rid, synced_at) "
                + "VALUES (?, 'Active', 'Active', ?, CURRENT_TIMESTAMP)", companyId, merchantRid);
    }
}
