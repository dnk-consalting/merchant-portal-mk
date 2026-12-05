package az.millikart.common.security;

import org.springframework.util.AntPathMatcher;
import org.springframework.util.PathMatcher;

// Единственный список путей без токена, второго не заводить. Добавить путь — открыть его всем.
public final class PublicEndpoints {

    // Токена здесь нет: пользователь ещё не вошёл, а плательщик — не пользователь портала. * — ровно один сегмент
    // пути.
    public static final String[] PUBLIC_API = {
            "/api/v1/auth/**",
            "/api/v1/payment-links/*/open",
            "/api/v1/payment-links/redirect/**"
    };

    // Защищены не токеном: management-порт доступен только с этой машины (127.0.0.1). На рабочем порту сейчас 404.
    public static final String[] INFRASTRUCTURE = {
            "/actuator/**"
    };

    // Открыты только при springdoc.api-docs.enabled, по умолчанию он выключен.
    public static final String[] SWAGGER = {
            "/swagger-ui.html",
            "/swagger-ui/**",
            "/v3/api-docs",
            "/v3/api-docs/**",
            "/v3/api-docs.yaml"
    };

    private static final PathMatcher MATCHER = new AntPathMatcher();

    private PublicEndpoints() {
    }

    // SWAGGER сюда не добавлять: он открыт только при включённом флаге.
    public static boolean isPublic(String path) {
        return matchesAny(PUBLIC_API, path) || matchesAny(INFRASTRUCTURE, path);
    }

    // Проверять только вместе с флагом springdoc.api-docs.enabled.
    public static boolean isSwagger(String path) {
        return matchesAny(SWAGGER, path);
    }

    private static boolean matchesAny(String[] patterns, String path) {
        if (path == null) {
            return false;
        }
        for (String pattern : patterns) {
            if (MATCHER.match(pattern, path)) {
                return true;
            }
        }
        return false;
    }
}
