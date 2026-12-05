package az.millikart.ecom.config;

import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

// @Primary с нашей базы не снимать: миграции уйдут в чужую. Пул к шлюзу маленький, чтобы не мешать авторизациям, и без
// менеджера транзакций: писать туда нельзя.
@Configuration
public class TxpgDataSourceConfig {

    public static final String TXPG_JDBC = "txpgJdbcTemplate";

    @Bean
    @Primary
    @ConfigurationProperties("spring.datasource")
    public DataSourceProperties portalDataSourceProperties() {
        return new DataSourceProperties();
    }

    @Bean
    @Primary
    @ConfigurationProperties("spring.datasource.hikari")
    public DataSource dataSource(DataSourceProperties portalDataSourceProperties) {
        return portalDataSourceProperties.initializeDataSourceBuilder()
                .type(HikariDataSource.class)
                .build();
    }

    @Bean
    @ConfigurationProperties("ecom.txpg.datasource")
    public DataSourceProperties txpgDataSourceProperties() {
        return new DataSourceProperties();
    }

    // Только чтение включено на самом пуле, чтобы случайный INSERT не прошёл.
    @Bean("txpgDataSource")
    @ConfigurationProperties("ecom.txpg.datasource.hikari")
    public DataSource txpgDataSource(@Qualifier("txpgDataSourceProperties") DataSourceProperties properties) {
        requireGatewaySettings(properties);
        HikariDataSource dataSource = properties.initializeDataSourceBuilder()
                .type(HikariDataSource.class)
                .build();
        dataSource.setReadOnly(true);
        dataSource.setPoolName("txpg-read");
        return dataSource;
    }

    // Пул ленивый: без этой проверки сервис стартовал бы без адреса и учётки. Незаданная переменная приходит текстом
    // «${…}».
    static void requireGatewaySettings(DataSourceProperties properties) {
        requireSet(properties.getUrl(), "ECOM_TXPG_URL", "address");
        requireSet(properties.getUsername(), "ECOM_TXPG_USERNAME", "user name");
        requireSet(properties.getPassword(), "ECOM_TXPG_PASSWORD", "password");
    }

    private static void requireSet(String value, String variable, String what) {
        if (value == null || value.isBlank() || value.startsWith("${")) {
            throw new IllegalStateException("The environment variable " + variable + " is not set: ecom has no "
                    + what + " for the provider gateway database.\n"
                    + "How to fix: set " + variable + " in the environment of the ecom service "
                    + "(project_docs/guides/deployment_guide.md, section 8.3). There is no default on purpose: the gateway is someone else's database.");
        }
    }

    @Bean(TXPG_JDBC)
    public NamedParameterJdbcTemplate txpgJdbcTemplate(@Qualifier("txpgDataSource") DataSource txpgDataSource,
                                                       TxpgProperties properties) {
        JdbcTemplate template = new JdbcTemplate(txpgDataSource);
        // Свой таймаут, чтобы долгая выписка не держала соединение к боевому шлюзу.
        template.setQueryTimeout((int) properties.getQueryTimeout().toSeconds());
        template.setFetchSize(properties.getFetchSize());
        return new NamedParameterJdbcTemplate(template);
    }
}
