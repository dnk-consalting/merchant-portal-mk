package az.millikart.auth.security;

import az.millikart.auth.exception.AuthErrorCode;
import az.millikart.common.exception.TooManyRequestsException;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

// Без лимита на адрес любой, зная почту, заблокирует чужую учётку. Счётчики в памяти: запись в базу на каждую неудачу
// сама создала бы нагрузку.
@Component
public class LoginRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(LoginRateLimiter.class);

    // Для мониторинга. Много таких адресов сразу — распределённый перебор, его лимит не ловит.
    static final String LOGIN_RATE_LIMITED_MARKER = "LOGIN_RATE_LIMITED";

    // Счётчики и пороги в ответ не писать.
    private static final String MESSAGE = "Too many login attempts. Please try again later.";

    // При переполнении старые записи вытесняются, и такой адрес получает новые попытки.
    private static final int MAX_TRACKED_ADDRESSES = 100_000;

    private final boolean enabled;
    private final int maxFailures;
    private final Duration window;
    private final Cache<String, Integer> failures;
    // Неудачи по логинам: успешный вход снимает только свои.
    private final Cache<AddressLogin, Integer> failuresByLogin;

    private record AddressLogin(String clientIp, String login) {
    }

    // Попытки, которые идут прямо сейчас. Проверять и занимать место под одним замком, без обращений к базе.
    private final Map<String, Integer> inFlightByAddress = new HashMap<>();
    private final Set<String> inFlightLogins = new HashSet<>();

    @Autowired // Spring должен взять этот конструктор, второй — для тестов.
    public LoginRateLimiter(@Value("${auth.login.rate-limit.enabled}") boolean enabled,
                            @Value("${auth.login.rate-limit.max-failures}") int maxFailures,
                            @Value("${auth.login.rate-limit.window}") Duration window) {
        this(enabled, maxFailures, window, Ticker.systemTicker());
    }

    // Для тестов: время задаёт ticker.
    LoginRateLimiter(boolean enabled, int maxFailures, Duration window, Ticker ticker) {
        if (maxFailures < 1) {
            throw new IllegalStateException("auth.login.rate-limit.max-failures must be at least 1, got " + maxFailures);
        }
        if (window == null || window.isZero() || window.isNegative()) {
            throw new IllegalStateException("auth.login.rate-limit.window must be a positive duration, got " + window);
        }
        this.enabled = enabled;
        this.maxFailures = maxFailures;
        this.window = window;
        this.failures = Caffeine.newBuilder()
                .expireAfterWrite(window)
                .maximumSize(MAX_TRACKED_ADDRESSES)
                .ticker(ticker)
                .build();
        // Вытесненную запись успешный вход не снимет: адрес просто дольше остаётся под счётом.
        this.failuresByLogin = Caffeine.newBuilder()
                .expireAfterWrite(window)
                .maximumSize(MAX_TRACKED_ADDRESSES)
                .ticker(ticker)
                .build();
        if (enabled) {
            log.info("Login rate limit: {} failed attempts per {} per client address", maxFailures, window);
        } else {
            log.warn("Login rate limit is DISABLED (auth.login.rate-limit.enabled=false) — "
                    + "failed login attempts are not capped per client address");
        }
    }

    // Звать до поиска пользователя и BCrypt, закрывать после проверки пароля. Место занимать сразу: иначе залп попыток
    // обойдёт лимит, а второй вход в тот же логин будет ждать с занятым соединением.
    public Attempt begin(String clientIp, String login) {
        if (!enabled) {
            return new Attempt(null, null, null);
        }
        synchronized (this) {
            if (login != null && inFlightLogins.contains(login)) {
                log.info("Refused a login attempt for {}: another attempt for this login is in progress", login);
                throw new TooManyRequestsException(AuthErrorCode.TOO_MANY_ATTEMPTS.name(), MESSAGE, Duration.ofSeconds(1));
            }
            if (clientIp != null) {
                int failed = Optional.ofNullable(failures.getIfPresent(clientIp)).orElse(0);
                int inFlight = inFlightByAddress.getOrDefault(clientIp, 0);
                if (failed + inFlight >= maxFailures) {
                    Duration retryAfter = failed >= maxFailures ? remainingWindow(clientIp) : Duration.ofSeconds(1);
                    log.warn("{}: {} failed and {} running login attempts from {} — refusing further attempts for {}",
                            LOGIN_RATE_LIMITED_MARKER, failed, inFlight, clientIp, retryAfter);
                    throw new TooManyRequestsException(AuthErrorCode.TOO_MANY_ATTEMPTS.name(), MESSAGE, retryAfter);
                }
                inFlightByAddress.merge(clientIp, 1, Integer::sum);
            }
            if (login != null) {
                inFlightLogins.add(login);
            }
        }
        return new Attempt(this, clientIp, login);
    }

    private synchronized void end(String clientIp, String login) {
        if (clientIp != null) {
            inFlightByAddress.computeIfPresent(clientIp, (address, count) -> count > 1 ? count - 1 : null);
        }
        if (login != null) {
            inFlightLogins.remove(login);
        }
    }

    // Закрывать всегда, и при отказе, и при исключении: иначе место в лимите останется занятым.
    public static final class Attempt implements AutoCloseable {

        private final LoginRateLimiter limiter;
        private final String clientIp;
        private final String login;
        private boolean closed;

        private Attempt(LoginRateLimiter limiter, String clientIp, String login) {
            this.limiter = limiter;
            this.clientIp = clientIp;
            this.login = login;
        }

        @Override
        public void close() {
            if (!closed && limiter != null) {
                closed = true;
                limiter.end(clientIp, login);
            }
        }
    }

    // Несуществующий логин тоже считается. true — один раз за окно, чтобы в журнал шла одна запись.
    public boolean recordFailure(String clientIp, String login) {
        if (!enabled || clientIp == null) {
            return false;
        }
        failuresByLogin.asMap().merge(new AddressLogin(clientIp, login), 1, Integer::sum);
        int count = failures.asMap().merge(clientIp, 1, Integer::sum);
        if (count == maxFailures) {
            log.warn("{}: address {} reached {} failed login attempts; blocked for {}",
                    LOGIN_RATE_LIMITED_MARKER, clientIp, count, window);
            return true;
        }
        return false;
    }

    // Успешный вход снимает только неудачи своего логина: иначе, входя под собой, можно без конца перебирать чужие
    // пароли.
    public void clearFailuresOf(String clientIp, String login) {
        if (clientIp == null) {
            return;
        }
        Integer own = failuresByLogin.asMap().remove(new AddressLogin(clientIp, login));
        if (own != null) {
            failures.asMap().computeIfPresent(clientIp, (address, total) -> total > own ? total - own : null);
        }
    }

    // Отбитые попытки блокировку не продлевают.
    private Duration remainingWindow(String clientIp) {
        Duration left = failures.policy().expireAfterWrite()
                .flatMap(expiration -> expiration.ageOf(clientIp))
                .map(window::minus)
                .orElse(window);
        return left.isNegative() || left.isZero() ? Duration.ofSeconds(1) : left;
    }

    // Для тестов.
    Optional<Integer> failuresOf(String clientIp) {
        return Optional.ofNullable(failures.getIfPresent(clientIp));
    }
}
