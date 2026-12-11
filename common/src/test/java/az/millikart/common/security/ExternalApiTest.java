package az.millikart.common.security;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

// Граница внешнего API: токен клиента действует только на ней, остальные токены на ней не принимаются.
class ExternalApiTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/ext/v1/payment-links",
            "/api/ext/v1/payment-links/3f7c1a2e-0000-0000-0000-000000000001/cancel",
            "/api/ext/v1/payments/3f7c1a2e-0000-0000-0000-000000000002/refresh",
            "/api/ext/v2/anything",
            "/api/ext"
    })
    void isExternal_coversEveryVersionOfTheExternalApi(String path) {
        assertTrue(ExternalApi.isExternal(path));
    }

    // Путь, лишь похожий на внешний API, им не считается.
    @ParameterizedTest
    @ValueSource(strings = {
            "/api/v1/payment-links",
            "/api/v1/auth/token",
            "/api/external/v1/payment-links",
            "/api/extra",
            "/api/EXT/v1/payment-links",
            "/ext/v1/payment-links",
            "/",
            ""
    })
    void isExternal_rejectsEverythingElse(String path) {
        assertFalse(ExternalApi.isExternal(path));
    }

    @Test
    void isExternal_withoutAPath_isFalse() {
        assertFalse(ExternalApi.isExternal(null));
    }

    @Test
    void anApiClient_isAllowedOnTheExternalApiOnly() {
        assertTrue(ExternalApi.allows("API_CLIENT", "/api/ext/v1/payment-links"));
        assertFalse(ExternalApi.allows("API_CLIENT", "/api/v1/payment-links"));
        assertFalse(ExternalApi.allows("API_CLIENT", "/api/v1/users"));
    }

    // Незнакомая роль и роль в другом регистре — не клиент: на внешний API ей нельзя.
    @ParameterizedTest
    @ValueSource(strings = {"SYSTEM_ADMIN", "COMPANY_HEAD", "COMPANY_MANAGER", "COMPANY_EMPLOYEE", "AUDITOR",
            "api_client", "ROLE_API_CLIENT", " API_CLIENT", "HACKER"})
    void everyOtherRole_isAllowedEverywhereButTheExternalApi(String role) {
        assertFalse(ExternalApi.allows(role, "/api/ext/v1/payment-links"), role);
        assertTrue(ExternalApi.allows(role, "/api/v1/payment-links"), role);
    }

    @Test
    void aTokenWithoutARole_isNotAnApiClient() {
        assertFalse(ExternalApi.allows(null, "/api/ext/v1/payment-links"));
    }

    // Тот же текст, что UserPrincipal выдаёт клиенту: по нему правило проверяет SecurityConfig.
    @Test
    void theClientAuthority_isWhatThePrincipalOfAnApiClientCarries() {
        UserPrincipal client = new UserPrincipal("7", "mpc_3f2a9c1b7d4e5a60", "API_CLIENT", "comp-01");

        assertTrue(client.getAuthorities().stream()
                .anyMatch(authority -> ExternalApi.CLIENT_AUTHORITY.equals(authority.getAuthority())));
    }
}
