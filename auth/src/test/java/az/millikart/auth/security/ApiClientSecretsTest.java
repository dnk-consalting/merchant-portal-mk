package az.millikart.auth.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Base64;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

// Идентификатор клиента — mpc_ и 16 шестнадцатеричных цифр, секрет — 32 случайных байта.
class ApiClientSecretsTest {

    @Test
    void aClientId_isThePrefixAnd16HexCharacters_andFitsItsColumn() {
        String clientId = ApiClientSecrets.newClientId();

        assertTrue(clientId.matches("mpc_[0-9a-f]{16}"), clientId);
        assertTrue(clientId.length() <= 32, "the client_id column is 32 characters wide");
    }

    @Test
    void aSecret_is32RandomBytesInUrlSafeBase64() {
        String secret = ApiClientSecrets.newSecret();

        assertTrue(secret.matches("[A-Za-z0-9_-]{43}"), secret);
        assertEquals(32, Base64.getUrlDecoder().decode(secret).length);
    }

    @Test
    void everyCall_givesANewValue() {
        Set<String> clientIds = new HashSet<>();
        Set<String> secrets = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            clientIds.add(ApiClientSecrets.newClientId());
            secrets.add(ApiClientSecrets.newSecret());
        }

        assertEquals(200, clientIds.size());
        assertEquals(200, secrets.size());
    }
}
