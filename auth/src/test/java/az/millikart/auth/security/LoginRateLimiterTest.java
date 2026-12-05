package az.millikart.auth.security;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import az.millikart.common.exception.TooManyRequestsException;
import com.github.benmanes.caffeine.cache.Ticker;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

// Время задаёт тест, поэтому ждать конца окна не нужно.
class LoginRateLimiterTest {

    private static final Duration WINDOW = Duration.ofMinutes(15);
    private static final int MAX_FAILURES = 3;
    private static final String IP = "203.0.113.7";
    private static final String STRANGER = "someone-else@millikart.az";
    private static final String OWNER = "owner@millikart.az";

    @Test
    @DisplayName("8. max-failures attempts pass, the next one is refused")
    void failuresUpToTheLimitPass_theNextIsRefused() {
        FakeTicker ticker = new FakeTicker();
        LoginRateLimiter limiter = limiter(true, ticker);

        for (int i = 0; i < MAX_FAILURES; i++) {
            assertDoesNotThrow(() -> attempt(limiter, IP), "attempt " + i + " must still be allowed");
            limiter.recordFailure(IP, STRANGER);
        }

        TooManyRequestsException refused = assertThrows(TooManyRequestsException.class, () -> attempt(limiter, IP));
        assertTrue(refused.getRetryAfter().compareTo(Duration.ZERO) > 0, "Retry-After must be positive");
        assertTrue(refused.getRetryAfter().compareTo(WINDOW) <= 0, "Retry-After must not exceed the window");
    }

    // Вход снимает с адреса только неудачи своего логина: иначе он скрывал бы перебор чужих.
    @Test
    @DisplayName("9. a successful login clears only its own failures from the address")
    void successClearsOnlyItsOwnFailures() {
        LoginRateLimiter limiter = limiter(true, new FakeTicker());
        limiter.recordFailure(IP, OWNER);
        for (int i = 0; i < MAX_FAILURES - 1; i++) {
            limiter.recordFailure(IP, STRANGER);
        }
        assertThrows(TooManyRequestsException.class, () -> attempt(limiter, IP));

        limiter.clearFailuresOf(IP, OWNER);

        assertDoesNotThrow(() -> attempt(limiter, IP));
        assertEquals(java.util.Optional.of(MAX_FAILURES - 1), limiter.failuresOf(IP));

        limiter.clearFailuresOf(IP, OWNER);
        assertEquals(java.util.Optional.of(MAX_FAILURES - 1), limiter.failuresOf(IP),
                "a login without failures of its own clears nothing");
        limiter.clearFailuresOf(IP, STRANGER);
        assertEquals(java.util.Optional.empty(), limiter.failuresOf(IP));
    }

    @Test
    @DisplayName("10. the counter is empty again once the window has passed")
    void theWindowExpiresTheCounter() {
        FakeTicker ticker = new FakeTicker();
        LoginRateLimiter limiter = limiter(true, ticker);
        for (int i = 0; i < MAX_FAILURES; i++) {
            limiter.recordFailure(IP, STRANGER);
        }
        assertThrows(TooManyRequestsException.class, () -> attempt(limiter, IP));

        ticker.advance(WINDOW.plusSeconds(1));

        assertEquals(java.util.Optional.empty(), limiter.failuresOf(IP));
        assertDoesNotThrow(() -> attempt(limiter, IP));
    }

    @Test
    @DisplayName("11. addresses are counted independently")
    void addressesAreIndependent() {
        LoginRateLimiter limiter = limiter(true, new FakeTicker());
        for (int i = 0; i < MAX_FAILURES; i++) {
            limiter.recordFailure(IP, STRANGER);
        }

        assertThrows(TooManyRequestsException.class, () -> attempt(limiter, IP));
        assertDoesNotThrow(() -> attempt(limiter, "198.51.100.4"));
    }

    // Отключение лимита — только для локальной отладки.
    @Test
    @DisplayName("12. disabled: nothing is counted and nothing is refused")
    void disabledLimiterRefusesNothing() {
        LoginRateLimiter limiter = limiter(false, new FakeTicker());

        for (int i = 0; i < MAX_FAILURES * 10; i++) {
            limiter.recordFailure(IP, STRANGER);
        }

        assertDoesNotThrow(() -> attempt(limiter, IP));
        assertEquals(java.util.Optional.empty(), limiter.failuresOf(IP));
        limiter.begin(IP, OWNER);
        assertDoesNotThrow(() -> limiter.begin(IP, OWNER).close());
    }

    @Test
    @DisplayName("a nonsensical configuration is refused at startup, not silently ignored")
    void invalidConfigurationIsRefused() {
        assertThrows(IllegalStateException.class, () -> new LoginRateLimiter(true, 0, WINDOW, new FakeTicker()));
        assertThrows(IllegalStateException.class, () -> new LoginRateLimiter(true, 3, Duration.ZERO, new FakeTicker()));
        assertThrows(IllegalStateException.class, () -> new LoginRateLimiter(true, 3, null, new FakeTicker()));
    }

    // Залп одновременных попыток не проходит мимо лимита: идущая попытка уже занимает место.
    @Test
    @DisplayName("13. running attempts take up the address allowance until they end")
    void runningAttemptsReserveTheAllowance() {
        LoginRateLimiter limiter = limiter(true, new FakeTicker());
        java.util.List<LoginRateLimiter.Attempt> running = new java.util.ArrayList<>();
        for (int i = 0; i < MAX_FAILURES; i++) {
            running.add(limiter.begin(IP, "login-" + i + "@millikart.az"));
        }

        TooManyRequestsException refused = assertThrows(TooManyRequestsException.class,
                () -> limiter.begin(IP, "one-more@millikart.az"));
        assertEquals(Duration.ofSeconds(1), refused.getRetryAfter());
        assertEquals(java.util.Optional.empty(), limiter.failuresOf(IP), "a reservation is not a failure");

        running.getFirst().close();
        assertDoesNotThrow(() -> limiter.begin(IP, "one-more@millikart.az").close());
    }

    // Вторая попытка в тот же логин сразу получает отказ: ожидая первую, она держала бы соединение с базой.
    @Test
    @DisplayName("14. a login with an attempt running refuses a second one at once")
    void aSecondAttemptOnTheSameLoginIsRefusedWhileTheFirstRuns() {
        LoginRateLimiter limiter = limiter(true, new FakeTicker());
        LoginRateLimiter.Attempt first = limiter.begin(IP, OWNER);

        assertThrows(TooManyRequestsException.class, () -> limiter.begin("198.51.100.9", OWNER));

        first.close();
        first.close();
        assertDoesNotThrow(() -> limiter.begin("198.51.100.9", OWNER).close());
        assertDoesNotThrow(() -> limiter.begin(IP, STRANGER).close());
    }

    private static void attempt(LoginRateLimiter limiter, String clientIp) {
        limiter.begin(clientIp, STRANGER).close();
    }

    private static LoginRateLimiter limiter(boolean enabled, Ticker ticker) {
        return new LoginRateLimiter(enabled, MAX_FAILURES, WINDOW, ticker);
    }

    // Часы, которые двигает только тест.
    private static final class FakeTicker implements Ticker {

        private long nanos;

        @Override
        public long read() {
            return nanos;
        }

        void advance(Duration by) {
            nanos += by.toNanos();
        }
    }
}
