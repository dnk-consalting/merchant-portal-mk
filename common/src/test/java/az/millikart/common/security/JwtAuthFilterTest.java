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

    private MockHttpServletResponse run(String token, FilterChain chain) throws Exception {
        return run(filter("", false), token, chain);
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
