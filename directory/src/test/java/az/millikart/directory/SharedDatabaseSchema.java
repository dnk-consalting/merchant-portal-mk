package az.millikart.directory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;

import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.DirectoryResourceAccessor;

// Создаёт таблицы других сервисов их настоящими миграциями: переименованная там колонка должна ломать тесты.
final class SharedDatabaseSchema {

    private static final String CHANGELOG = "db/changelog/db.changelog-master.xml";

    private SharedDatabaseSchema() {
    }

    static void applyPblChangelog(Connection connection) throws Exception {
        applyChangelog(connection, "pbl");
    }

    // Запускать после directory: ecom дополняет terminals, но не создаёт.
    static void applyEcomChangelog(Connection connection) throws Exception {
        applyChangelog(connection, "ecom");
    }

    private static void applyChangelog(Connection connection, String module) throws Exception {
        Path resources = repositoryRoot().resolve(module + "/src/main/resources");
        if (!Files.isDirectory(resources)) {
            throw new IllegalStateException(module + " resources not found at " + resources
                    + " — this test reads " + module + "'s changelog from the source tree");
        }
        Database database = DatabaseFactory.getInstance()
                .findCorrectDatabaseImplementation(new JdbcConnection(connection));
        try (DirectoryResourceAccessor accessor = new DirectoryResourceAccessor(resources);
             Liquibase liquibase = new Liquibase(CHANGELOG, accessor, database)) {
            liquibase.update(new Contexts(), new LabelExpression());
        }
    }

    // Корень ищем по каталогам модулей, а не по settings.gradle: он есть и внутри модулей.
    static Path repositoryRoot() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null) {
            if (Files.isDirectory(current.resolve("pbl/src/main/resources"))
                    && Files.isDirectory(current.resolve("directory/src/main/resources"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("repository root not found above " + Path.of("").toAbsolutePath()
                + " — expected a directory containing both pbl/ and directory/ module sources");
    }
}
