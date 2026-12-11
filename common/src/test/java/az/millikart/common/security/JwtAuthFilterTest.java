package az.millikart.common.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.FilterChain;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

// Истёкший токен не шумит в логе, а логин пользователя не остаётся в потоке для следующего запроса.
class JwtAuthFilterTest {

    private static final String SECRET = "test-only-jwt-secret-not-used-anywhere-else-0123456789";
    private static final String OTHER_SECRET = "another-test-only-jwt-secret-0123456789-abcdef";
    private static final String SECURE_PATH = "/api/v1/payment-links";
    private static final String EXTERNAL_PATH = "/api/ext/v1/payment-links";

    private final JwtProvider provider = new JwtProvider(SECRET, 60_000);
    private Logger filterLogger;
    private ListAppender<ILoggingEvent> events;

    @BeforeEach
    void captureLogs() {
        filterLogger = (Logger) LoggerFactory.getLogger(JwtAuthFilter.class);
        events = new ListAppender<>();
        events.start();
        filterLogger.addAppender(events);
    }

    @AfterEach
    void releaseLogs() {
        filterLogger.detachAppender(events);
    }

    @Test
    void anExpiredToken_isRefusedWithoutAnErrorOrAWarning() throws Exception {
        String expired = new JwtProvider(SECRET, -60_000).generateToken("1", "head@comp1.com", "COMPANY_HEAD", "comp-01");

        MockHttpServletResponse response = run(expired, (request, ignored) -> {
            throw new AssertionError("an expired token must not reach the controller");
        });

        assertEquals(401, response.getStatus());
        assertTrue(atLeast(Level.WARN).isEmpty(), atLeast(Level.WARN).toString());
    }

    @Test
    void aForgedToken_isOneWarningWithoutAStackTrace() throws Exception {
        String forged = new JwtProvider(OTHER_SECRET, 60_000).generateToken("1", "head@comp1.com", "SYSTEM_ADMIN", null);

        MockHttpServletResponse response = run(forged, (request, ignored) -> {
            throw new AssertionError("a forged token must not reach the controller");
        });

        assertEquals(401, response.getStatus());
        List<ILoggingEvent> warnings = atLeast(Level.WARN);
        assertEquals(1, warnings.size(), warnings.toString());
        assertEquals(Level.WARN, warnings.getFirst().getLevel());
        assertNull(warnings.getFirst().getThrowableProxy(), "no stack trace for a refused token");
    }

    // Токен без роли или логина — 401: умолчание дало бы права, которых в нём нет.
    @Test
    void aSignedTokenWithoutRoleOrSubject_isRefused() throws Exception {
        for (String token : new String[] {
                provider.generateToken("1", "head@comp1.com", null, "comp-01"),
                provider.generateToken("1", "head@comp1.com", "", "comp-01"),
                provider.generateToken("1", null, "COMPANY_HEAD", "comp-01")}) {
            MockHttpServletResponse response = run(token, (request, ignored) -> {
                throw new AssertionError("a token without role or subject must not reach the controller");
            });

            assertEquals(401, response.getStatus());
        }
    }

    @Test
    void theSignedInLogin_isInTheMdcForTheRequestOnly() throws Exception {
        AtomicReference<String> seen = new AtomicReference<>();

        MockHttpServletResponse response = run(provider.generateToken("1", "head@comp1.com", "COMPANY_HEAD", "comp-01"),
                (request, ignored) -> seen.set(MDC.get(JwtAuthFilter.MDC_USER_KEY)));

        assertEquals(200, response.getStatus());
        assertEquals("head@comp1.com", seen.get());
        assertNull(MDC.get(JwtAuthFilter.MDC_USER_KEY), "the login must not outlive the request on this thread");
    }

    // Право на DMS-ссылки даёт только true в токене; без поля или со строкой "true" права нет.
    @Test
    void theDmsLinksClaim_grantsTheRightOnlyWhenItIsTrue() throws Exception {
        assertTrue(principalOf(provider.generateToken("1", "head@comp1.com", "COMPANY_HEAD", "comp-01", true))
                .isDmsLinksAllowed());
        assertFalse(principalOf(provider.generateToken("1", "head@comp1.com", "COMPANY_HEAD", "comp-01", false))
                .isDmsLinksAllowed());
        assertFalse(principalOf(provider.generateToken("1", "head@comp1.com", "COMPANY_HEAD", "comp-01"))
                .isDmsLinksAllowed());

        String withoutTheClaim = Jwts.builder()
                .setClaims(Map.of("userId", "1", "role", "COMPANY_HEAD"))
                .setSubject("head@comp1.com")
                .setExpiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8)), SignatureAlgorithm.HS256)
                .compact();
        assertFalse(principalOf(withoutTheClaim).isDmsLinksAllowed());
        String asText = Jwts.builder()
                .setClaims(Map.of("userId", "1", "role", "COMPANY_HEAD", JwtProvider.DMS_LINKS_CLAIM, "true"))
                .setSubject("head@comp1.com")
                .setExpiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8)), SignatureAlgorithm.HS256)
                .compact();
        assertFalse(principalOf(asText).isDmsLinksAllowed());
    }

    private UserPrincipal principalOf(String token) throws Exception {
        AtomicReference<UserPrincipal> seen = new AtomicReference<>();
        MockHttpServletResponse response = run(token, (request, ignored) ->
                seen.set((UserPrincipal) SecurityContextHolder.getContext().getAuthentication().getPrincipal()));
        assertEquals(200, response.getStatus());
        return seen.get();
    }

    // Статический токен включён, но пуст — сервис не стартует: иначе подошёл бы пустой Bearer.
    @Test
    void staticTokenEnabledWithoutAValue_refusesToStart() {
        for (String empty : new String[] {"", "   ", null}) {
            assertThrows(IllegalStateException.class, () -> filter(empty, true));
        }
    }

    // При выключенном флаге статический токен не работает.
    @Test
    void staticToken_whenDisabled_isRefusedLikeAnyInvalidToken() throws Exception {
        MockHttpServletResponse response = run(filter("static-integration-token", false), "static-integration-token",
                (request, ignored) -> {
                    throw new AssertionError("a disabled static token must not reach the controller");
                });

        assertEquals(401, response.getStatus());
    }

    // Верный статический токен даёт администратора без компании, неверный — 401.
    @Test
    void staticToken_whenEnabled_signsInAnAdminWithoutACompany_andOnlyForTheExactValue() throws Exception {
        JwtAuthFilter filter = filter("static-integration-token", true);
        AtomicReference<UserPrincipal> seen = new AtomicReference<>();

        MockHttpServletResponse accepted = run(filter, "static-integration-token", (request, ignored) ->
                seen.set((UserPrincipal) SecurityContextHolder.getContext().getAuthentication().getPrincipal()));
        assertEquals(200, accepted.getStatus());
        assertEquals(Role.SYSTEM_ADMIN, UserPrincipal.getRole(seen.get()));
        assertNull(UserPrincipal.getCompanyId(seen.get()));

        for (String wrong : new String[] {"static-integration", "static-integration-token-x", "STATIC-INTEGRATION-TOKEN"}) {
            MockHttpServletResponse refused = run(filter, wrong, (request, ignored) -> {
                throw new AssertionError("a wrong static token must not reach the controller: " + wrong);
            });
            assertEquals(401, refused.getStatus(), wrong);
        }
    }

    // Токен клиента внешнего API действует только на его адресах.
    @Test
    void anApiClientToken_passesOnTheExternalApi_andIsRefusedEverywhereElse() throws Exception {
        String client = provider.generateToken("7", "mpc_3f2a9c1b7d4e5a60", "API_CLIENT", "comp-01");
        AtomicReference<UserPrincipal> seen = new AtomicReference<>();

        MockHttpServletResponse accepted = runAt(EXTERNAL_PATH, client, (request, ignored) ->
                seen.set((UserPrincipal) SecurityContextHolder.getContext().getAuthentication().getPrincipal()));
        assertEquals(200, accepted.getStatus());
        assertEquals(Role.API_CLIENT, UserPrincipal.getRole(seen.get()));
        assertEquals("mpc_3f2a9c1b7d4e5a60", seen.get().getUsername());

        for (String path : new String[] {SECURE_PATH, "/api/v1/users", "/api/v1/ecom/transactions", "/api/extra/v1"}) {
            MockHttpServletResponse refused = runAt(path, client, (request, ignored) -> {
                throw new AssertionError("an API client token must not reach " + path);
            });
            assertEquals(403, refused.getStatus(), path);
        }
    }

    // Токен пользователя, статический токен и токен с незнакомой ролью на внешнем API не принимаются.
    @Test
    void onlyAnApiClientToken_isAcceptedOnTheExternalApi() throws Exception {
        for (String role : new String[] {"SYSTEM_ADMIN", "COMPANY_HEAD", "AUDITOR", "api_client", "ROLE_API_CLIENT"}) {
            MockHttpServletResponse refused = runAt(EXTERNAL_PATH,
                    provider.generateToken("1", "user@comp1.com", role, "comp-01"), (request, ignored) -> {
                        throw new AssertionError("role " + role + " must not reach the external API");
                    });
            assertEquals(403, refused.getStatus(), role);
        }

        MockHttpServletRequest request = new MockHttpServletRequest("GET", EXTERNAL_PATH);
        request.addHeader("Authorization", "Bearer static-integration-token");
        MockHttpServletResponse byStaticToken = new MockHttpServletResponse();
        filter("static-integration-token", true).doFilter(request, byStaticToken, (ignoredRequest, ignored) -> {
            throw new AssertionError("the static token must not reach the external API");
        });
        assertEquals(403, byStaticToken.getStatus());
    }

    // Без токена внешний API отвечает 401, как любой закрытый путь.
    @Test
    void theExternalApi_withoutAToken_is401() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter("", false).doFilter(new MockHttpServletRequest("GET", EXTERNAL_PATH), response, (request, ignored) -> {
            throw new AssertionError("a request without a token must not reach the external API");
        });

        assertEquals(401, response.getStatus());
    }

    private MockHttpServletResponse run(String token, FilterChain chain) throws Exception {
        return run(filter("", false), token, chain);
    }

    private MockHttpServletResponse runAt(String path, String token, FilterChain chain) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        request.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter("", false).doFilter(request, response, chain);
        return response;
    }

    private JwtAuthFilter filter(String staticToken, boolean staticTokenEnabled) {
        return new JwtAuthFilter(provider, new SecurityErrorResponder(new ObjectMapper().findAndRegisterModules()),
                staticToken, staticTokenEnabled, false);
    }

    private MockHttpServletResponse run(JwtAuthFilter filter, String token, FilterChain chain) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", SECURE_PATH);
        request.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain);
        return response;
    }

    private List<ILoggingEvent> atLeast(Level level) {
        return events.list.stream().filter(event -> event.getLevel().isGreaterOrEqual(level)).toList();
    }
}
