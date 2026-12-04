package az.millikart.common.testing;

import org.springframework.boot.autoconfigure.jdbc.JdbcConnectionDetails;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

// Версия как в проде. Только @TestConfiguration: обычная конфигурация молча перевела бы на контейнер все тесты.
@TestConfiguration(proxyBeanMethods = false)
public class PostgresTestContainer {

    private static final DockerImageName IMAGE = DockerImageName.parse("postgres:16-alpine");

    // Без withReuse: иначе параллельные модули писали бы в одну базу.
    private static final PostgreSQLContainer<?> CONTAINER = new PostgreSQLContainer<>(IMAGE)
            .withDatabaseName("mp")
            .withUsername("mp")
            .withPassword("mp");

    static {
        CONTAINER.start();
    }

    // Для тестов без Spring.
    public static PostgreSQLContainer<?> instance() {
        return CONTAINER;
    }

    // Отдаём только адрес: контейнер-бин Spring остановил бы вместе с контекстом и оставил другие тесты без базы.
    @Bean
    public JdbcConnectionDetails postgresConnectionDetails() {
        return new JdbcConnectionDetails() {
            @Override
            public String getUsername() {
                return CONTAINER.getUsername();
            }

            @Override
            public String getPassword() {
                return CONTAINER.getPassword();
            }

            @Override
            public String getJdbcUrl() {
                return CONTAINER.getJdbcUrl();
            }
        };
    }
}
