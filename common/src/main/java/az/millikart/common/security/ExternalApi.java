package az.millikart.common.security;

import org.springframework.util.AntPathMatcher;
import org.springframework.util.PathMatcher;

// Граница внешнего API, одна на фильтр токена и SecurityConfig. Токен клиента действует только здесь, токен
// пользователя здесь не принимается. Наборами ролей сервисов границу не заменить: новая роль в них сама не закрыта.
public final class ExternalApi {

    public static final String PATTERN = "/api/ext/**";

    public static final String CLIENT_AUTHORITY = "ROLE_" + Role.API_CLIENT.name();

    private static final PathMatcher MATCHER = new AntPathMatcher();

    private ExternalApi() {
    }

    public static boolean isExternal(String path) {
        return path != null && MATCHER.match(PATTERN, path);
    }

    // rawRole — как в токене. Незнакомая роль — не клиент: на внешнем API ей отказ.
    public static boolean allows(String rawRole, String path) {
        return Role.API_CLIENT.name().equals(rawRole) == isExternal(path);
    }
}
