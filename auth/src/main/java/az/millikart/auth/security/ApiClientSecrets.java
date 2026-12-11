package az.millikart.auth.security;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

// Идентификатор и секрет клиента внешнего API. Секрет случайный, 256 бит: его не подобрать, поэтому хранится быстрым
// хэшем, а не BCrypt.
public final class ApiClientSecrets {

    public static final String CLIENT_ID_PREFIX = "mpc_";

    private static final int CLIENT_ID_BYTES = 8;
    private static final int SECRET_BYTES = 32;

    private static final SecureRandom RANDOM = new SecureRandom();

    private ApiClientSecrets() {
    }

    public static String newClientId() {
        return CLIENT_ID_PREFIX + HexFormat.of().formatHex(randomBytes(CLIENT_ID_BYTES));
    }

    public static String newSecret() {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes(SECRET_BYTES));
    }

    private static byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        RANDOM.nextBytes(bytes);
        return bytes;
    }
}
