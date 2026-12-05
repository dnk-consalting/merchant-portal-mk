package az.millikart.directory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import az.millikart.directory.repository.PaymentLinkStatusRepository;
import az.millikart.directory.repository.SharedTables;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Instant;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

// Терминал можно заблокировать и без таблиц pbl: directory мог стартовать первым.
@DisplayName("blocking a terminal survives a database without pbl's schema")
class PaymentLinkStatusRepositoryTest {

    private Connection keepAlive;
    private PaymentLinkStatusRepository repository;

    @BeforeEach
    void openEmptyDatabase(TestInfo testInfo) throws Exception {
        String url = "jdbc:h2:mem:no-pbl-" + testInfo.getTestMethod().orElseThrow().getName()
                + ";MODE=PostgreSQL";
        keepAlive = DriverManager.getConnection(url, "sa", "");

        DataSource dataSource = new DriverManagerDataSource(url, "sa", "");
        repository = new PaymentLinkStatusRepository(new SharedTables(dataSource));
    }

    @AfterEach
    void closeDatabase() throws Exception {
        keepAlive.close();
    }

    // Таблицы нет: все методы возвращают ноль и не выполняют запрос.
    @Test
    void withoutPaymentLinksTable_everyUpdateReportsNothingMoved() {
        Instant now = Instant.now();

        assertThatCode(() -> {
            assertThat(repository.suspendActiveLinks(5)).isZero();
            assertThat(repository.resumeSuspendedLinks(5, now)).isZero();
            assertThat(repository.expireSuspendedLinks(5, now)).isZero();
        }).doesNotThrowAnyException();
    }
}
