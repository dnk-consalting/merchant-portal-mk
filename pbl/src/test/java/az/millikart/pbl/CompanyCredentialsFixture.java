package az.millikart.pbl;

import az.millikart.common.security.CredentialCipher;
import org.springframework.jdbc.core.JdbcTemplate;

// Без логина и пароля компании pbl к провайдеру не обращается.
public final class CompanyCredentialsFixture {

    private CompanyCredentialsFixture() {
    }

    public static String loginOf(String companyId) {
        return "TerminalSys/" + companyId;
    }

    public static String passwordOf(String companyId) {
        return "secret-" + companyId;
    }

    public static void seed(JdbcTemplate jdbc, CredentialCipher cipher, String... companyIds) {
        for (String companyId : companyIds) {
            jdbc.update("DELETE FROM companies WHERE id = ?", companyId);
            jdbc.update("INSERT INTO companies (id, name, status, provider_login, provider_password) "
                            + "VALUES (?, ?, 'ACTIVE', ?, ?)",
                    companyId, "Company " + companyId, loginOf(companyId), cipher.encrypt(passwordOf(companyId)));
        }
    }
}
