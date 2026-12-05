package az.millikart.auth.service;

import az.millikart.auth.domain.RefreshToken;
import az.millikart.auth.repository.RefreshTokenRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

import lombok.Getter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// Токен — случайная строка, а не JWT: при refresh всё равно идём в базу, а подделать в нём нечего.
@Service
public class RefreshTokenService {

    private static final Logger log = LoggerFactory.getLogger(RefreshTokenService.class);

    // 256 бит, как у ключа access-токенов.
    private static final int TOKEN_BYTES = 32;

    private final RefreshTokenRepository repository;
    private final SecureRandom random = new SecureRandom();
    @Getter
    private final Duration ttl;
    @Getter
    private final Duration rotationGrace;
    @Getter
    private final Duration maxSession;

    public RefreshTokenService(RefreshTokenRepository repository,
                               @Value("${auth.refresh.ttl}") Duration ttl,
                               @Value("${auth.refresh.rotation-grace}") Duration rotationGrace,
                               @Value("${auth.refresh.max-session}") Duration maxSession) {
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            throw new IllegalStateException("auth.refresh.ttl must be a positive duration, got " + ttl);
        }
        if (rotationGrace == null || rotationGrace.isNegative()) {
            throw new IllegalStateException("auth.refresh.rotation-grace must not be negative, got " + rotationGrace);
        }
        if (maxSession == null || maxSession.isZero() || maxSession.isNegative()) {
            throw new IllegalStateException("auth.refresh.max-session must be a positive duration, got " + maxSession);
        }
        this.repository = repository;
        this.ttl = ttl;
        this.rotationGrace = rotationGrace;
        this.maxSession = maxSession;
    }

    // Уходит клиенту; сам токен в базе не хранится.
    public record IssuedRefreshToken(String token, Instant expiresAt, Instant sessionEndsAt) {
    }

    public Instant sessionEndOf(Instant sessionStartedAt) {
        return sessionStartedAt.plus(maxSession);
    }

    // При входе familyId новый, при refresh прежний, чтобы отозвать всю цепочку. Токен не живёт дольше сессии.
    @Transactional
    public IssuedRefreshToken issue(UUID userId, UUID familyId, Instant sessionStartedAt, Instant now) {
        String token = newToken();
        Instant sessionEndsAt = sessionEndOf(sessionStartedAt);
        Instant expiresAt = now.plus(ttl);
        if (expiresAt.isAfter(sessionEndsAt)) {
            expiresAt = sessionEndsAt;
        }
        // Не @CreationTimestamp: issued_at и expires_at считаются от одного момента, и тест может его задать.
        repository.save(RefreshToken.builder()
                .userId(userId)
                .tokenHash(sha256Hex(token))
                .familyId(familyId)
                .issuedAt(now)
                .expiresAt(expiresAt)
                .sessionStartedAt(sessionStartedAt)
                .build());
        return new IssuedRefreshToken(token, expiresAt, sessionEndsAt);
    }

    // Прочитанное обратно не сохранять: строку меняет только markRotated.
    public Optional<RefreshToken> find(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return Optional.empty();
        }
        return repository.findByTokenHash(sha256Hex(rawToken));
    }

    // false — токен успели отозвать: новый не выдавать.
    @Transactional
    public boolean markRotated(UUID tokenId, Instant now) {
        return repository.markRotatedIfLive(tokenId, now) == 1;
    }

    // Сначала замок, потом UPDATE: иначе токен, выпущенный параллельным refresh, останется живым.
    @Transactional
    public int revokeFamily(UUID familyId, Instant now) {
        repository.lockFamily(familyId);
        int revoked = repository.revokeFamily(familyId, now);
        log.info("Revoked {} refresh token(s) of family {}", revoked, familyId);
        return revoked;
    }

    // Замок до UPDATE, как в revokeFamily.
    @Transactional
    public int revokeAllForUser(UUID userId, Instant now) {
        repository.lockAllForUser(userId);
        int revoked = repository.revokeAllForUser(userId, now);
        if (revoked > 0) {
            log.info("Revoked {} refresh token(s) of user {}", revoked, userId);
        }
        return revoked;
    }

    @Transactional
    public int deleteExpired(Instant now) {
        int deleted = repository.deleteAllExpiredBefore(now);
        if (deleted > 0) {
            log.info("Deleted {} expired refresh token(s)", deleted);
        }
        return deleted;
    }

    private String newToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    // SHA-256, а не BCrypt: случайный токен не подобрать, а по хэшу его нужно искать.
    static String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available in this JVM", e);
        }
    }
}
