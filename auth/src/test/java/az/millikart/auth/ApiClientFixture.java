package az.millikart.auth;

import org.springframework.jdbc.core.JdbcTemplate;

// Кто заводит клиентов внешнего API, вызывает clean() в @AfterEach: на клиента ссылается компания, а компании
// чистят другие тесты.
final class ApiClientFixture {

    private ApiClientFixture() {
    }

    static void clean(JdbcTemplate jdbc) {
        jdbc.update("DELETE FROM api_client_terminals");
        jdbc.update("DELETE FROM api_clients");
    }
}
