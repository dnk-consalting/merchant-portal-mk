package az.millikart.auth.service;

import az.millikart.auth.domain.PasswordResetToken;
import az.millikart.auth.dto.PasswordResetConfigResponse;
import az.millikart.auth.repository.PasswordResetTokenRepository;
import az.millikart.common.exception.ResourceNotFoundException;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// Восстановление пароля по почте (Р-144): настройки, ссылки и частота писем. Порядок проверок и смена пароля —
// в AuthService, письма — PasswordResetMailer.
@Service
public class PasswordResetService {

    private static final Logger log = LoggerFactory.getLogger(PasswordResetService.class);

    // 256 бит, как у refresh-токена и шага входа.
    private static final int TOKEN_BYTES = 32;
    private static final int MAX_TRACKED = 100_000;

    private final boolean enabled;
    private final boolean mfaEnabled;
    private final Duration linkTtl;
    private final Duration resendAfter;
    private final int addressLimit;
    private final String portalBaseUrl;
    private final PasswordResetTokenRepository tokens;
    private final SecureRandom random = new SecureRandom();
    // Счётчики в памяти, как у лимита входа (Р-27): строка в базу на каждый запрос сделала бы защиту нагрузкой.
    private final Cache<String, Boolean> recentLogins;
    private final Cache<String, Integer> requestsByAddress;

    public PasswordResetService(@Value("${auth.password-reset.enabled}") boolean enabled,
                                @Value("${auth.mfa.enabled}") boolean mfaEnabled,
                                @Value("${auth.password-reset.link-ttl}") Duration linkTtl,
                                @Value("${auth.password-reset.resend-after}") Duration resendAfter,
                                @Value("${auth.password-reset.address-limit}") int addressLimit,
                                @Value("${auth.password-reset.address-window}") Duration addressWindow,
                                @Value("${auth.password-reset.portal-base-url:}") String portalBaseUrl,
                                @Value("${auth.password-reset.mail-from:}") String mailFrom,
                                @Value("${spring.mail.host:}") String mailHost,
                                PasswordResetTokenRepository tokens) {
        requirePositive("auth.password-reset.link-ttl", linkTtl);
        requirePositive("auth.password-reset.resend-after", resendAfter);
        requirePositive("auth.password-reset.address-window", addressWindow);
        if (addressLimit < 1) {
            throw new IllegalStateException("auth.password-reset.address-limit must be at least 1, got " + addressLimit);
        }
        // Включённый сброс без почты не отказывал бы, а молча не слал писем — поэтому отказ на старте.
        if (enabled) {
            requireSet("MAIL_HOST (spring.mail.host)", mailHost);
            requireSet("MAIL_FROM (auth.password-reset.mail-from)", mailFrom);
            requireSet("PORTAL_BASE_URL (auth.password-reset.portal-base-url)", portalBaseUrl);
            if (!portalBaseUrl.startsWith("https://") && !portalBaseUrl.startsWith("http://")) {
                throw new IllegalStateException("PORTAL_BASE_URL must start with https:// or http://, got " + portalBaseUrl);
            }
        }
        this.enabled = enabled;
        this.mfaEnabled = mfaEnabled;
        this.linkTtl = linkTtl;
        this.resendAfter = resendAfter;
        this.addressLimit = addressLimit;
        this.portalBaseUrl = portalBaseUrl == null ? "" : portalBaseUrl.replaceAll("/+$", "");
        this.tokens = tokens;
        this.recentLogins = Caffeine.newBuilder().expireAfterWrite(resendAfter).maximumSize(MAX_TRACKED).build();
        this.requestsByAddress = Caffeine.newBuilder().expireAfterWrite(addressWindow).maximumSize(MAX_TRACKED).build();
        if (enabled && !mfaEnabled) {
            log.warn("Password reset by email is OFF: the second factor is disabled (auth.mfa.enabled=false), "
                    + "and an email alone must not change a password");
        } else if (enabled) {
            log.info("Password reset by email is on: links live {}, one email per login per {}", linkTtl, resendAfter);
        }
    }

    // Ссылка, ушедшая в письмо; токен в базе не хранится.
    public record IssuedLink(UUID tokenId, String url) {

        @Override
        public String toString() {
            return "IssuedLink[tokenId=" + tokenId + ", url=***]";
        }
    }

    // Без второго фактора сброса нет: письмо было бы единственной проверкой.
    public boolean isActive() {
        return enabled && mfaEnabled;
    }

    // Выключенный сброс — 404, как несуществующий путь.
    public void requireActive() {
        if (!isActive()) {
            throw new ResourceNotFoundException("Not found");
        }
    }

    public PasswordResetConfigResponse config() {
        return new PasswordResetConfigResponse(isActive(), linkTtl.toMinutes(), resendAfter.toMinutes());
    }

    public Duration getLinkTtl() {
        return linkTtl;
    }

    // Запросы с адреса за окно. Значение — номер запроса: ровно на пороге вызывающий пишет журнал, один раз за окно.
    public int countRequestFrom(String clientIp) {
        if (clientIp == null) {
            return 1;
        }
        return requestsByAddress.asMap().merge(clientIp, 1, Integer::sum);
    }

    public int getAddressLimit() {
        return addressLimit;
    }

    // Одно письмо на логин за resend-after. Занимается и несуществующий логин: ответ не должен их различать.
    public boolean claimLogin(String login) {
        return recentLogins.asMap().putIfAbsent(login, Boolean.TRUE) == null;
    }

    // Прежние ссылки гаснут: живой остаётся только последняя.
    @Transactional
    public IssuedLink issue(UUID userId, Instant now) {
        tokens.voidAllOfUser(userId, now);
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        PasswordResetToken saved = tokens.save(PasswordResetToken.builder()
                .userId(userId)
                .tokenHash(RefreshTokenService.sha256Hex(token))
                .createdAt(now)
                .expiresAt(now.plus(linkTtl))
                .build());
        // Токен — во фрагменте: браузер не шлёт его серверу, он не попадает ни в лог nginx, ни в Referer.
        return new IssuedLink(saved.getId(), portalBaseUrl + "/reset-password#token=" + token);
    }

    public Optional<PasswordResetToken> findLive(String rawToken, Instant now) {
        if (rawToken == null || rawToken.isBlank()) {
            return Optional.empty();
        }
        return tokens.findByTokenHash(RefreshTokenService.sha256Hex(rawToken)).filter(token -> token.isLiveAt(now));
    }

    // false — ссылку уже израсходовал встречный запрос или она истекла.
    @Transactional
    public boolean consume(UUID tokenId, Instant now) {
        return tokens.markUsedIfLive(tokenId, now) == 1;
    }

    @Transactional
    public int voidAllOf(UUID userId, Instant now) {
        return tokens.voidAllOfUser(userId, now);
    }

    @Transactional
    public int deleteExpired(Instant now) {
        int deleted = tokens.deleteAllExpiredBefore(now);
        if (deleted > 0) {
            log.info("Deleted {} expired password reset link(s)", deleted);
        }
        return deleted;
    }

    private static void requirePositive(String name, Duration value) {
        if (value == null || value.isZero() || value.isNegative()) {
            throw new IllegalStateException(name + " must be a positive duration, got " + value);
        }
    }

    private static void requireSet(String name, String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Password reset is enabled (AUTH_PASSWORD_RESET_ENABLED=true), but "
                    + name + " is not set");
        }
    }
}
