package az.millikart.auth.service;

import az.millikart.auth.domain.MfaBackupCode;
import az.millikart.auth.domain.MfaChallenge;
import az.millikart.auth.domain.User;
import az.millikart.auth.repository.MfaBackupCodeRepository;
import az.millikart.auth.repository.MfaChallengeRepository;
import az.millikart.auth.security.BackupCodes;
import az.millikart.auth.security.Totp;
import az.millikart.common.security.CredentialCipher;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import lombok.Getter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// Сессию здесь не выдавать: это делает AuthService.
@Service
public class MfaService {

    private static final Logger log = LoggerFactory.getLogger(MfaService.class);

    // Такую длину советует RFC 4226.
    private static final int SECRET_BYTES = 20;
    private static final int CHALLENGE_TOKEN_BYTES = 32;

    private static final String HOW_TO_FIX = """
            How to fix:
              1. Generate a key:  openssl rand -base64 32
              2. Export it before starting auth:  export MFA_ENCRYPTION_KEY='<generated value>'
              3. Keep it apart from CREDENTIALS_ENCRYPTION_KEY. Changing the key makes the stored second-factor
                 secrets unreadable: every user would have to set the second factor up again.
            The key is read from the MFA_ENCRYPTION_KEY environment variable (property auth.mfa.encryption-key).
            Never commit it.""";

    @Getter
    private final boolean enabled;
    private final Duration challengeTtl;
    private final String issuer;
    private final CredentialCipher cipher;
    private final MfaChallengeRepository challenges;
    private final MfaBackupCodeRepository backupCodes;
    private final PasswordEncoder passwordEncoder;
    private final SecureRandom random = new SecureRandom();

    public MfaService(@Value("${auth.mfa.enabled}") boolean enabled,
                      @Value("${auth.mfa.challenge-ttl}") Duration challengeTtl,
                      @Value("${auth.mfa.issuer}") String issuer,
                      @Value("${auth.mfa.encryption-key}") String encryptionKey,
                      MfaChallengeRepository challenges,
                      MfaBackupCodeRepository backupCodes,
                      PasswordEncoder passwordEncoder) {
        if (challengeTtl == null || challengeTtl.isZero() || challengeTtl.isNegative()) {
            throw new IllegalStateException("auth.mfa.challenge-ttl must be a positive duration, got " + challengeTtl);
        }
        if (issuer == null || issuer.isBlank()) {
            throw new IllegalStateException("auth.mfa.issuer must not be blank");
        }
        this.enabled = enabled;
        this.challengeTtl = challengeTtl;
        this.issuer = issuer.strip();
        this.cipher = new CredentialCipher(encryptionKey, "Second-factor encryption key (MFA_ENCRYPTION_KEY)", HOW_TO_FIX);
        this.challenges = challenges;
        this.backupCodes = backupCodes;
        this.passwordEncoder = passwordEncoder;
        if (!enabled) {
            log.warn("Second factor at sign-in is DISABLED (auth.mfa.enabled=false) — a password alone opens a session");
        }
    }

    // Секрет отдаём один раз, при подключении.
    public record Enrollment(String secret, String otpauthUri) {

        @Override
        public String toString() {
            return "Enrollment[secret=***, otpauthUri=***]";
        }
    }

    // Токен уходит клиенту, в базе только его хэш.
    @Transactional
    public String issueChallenge(UUID userId, Instant now) {
        byte[] bytes = new byte[CHALLENGE_TOKEN_BYTES];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        challenges.save(MfaChallenge.builder()
                .userId(userId)
                .tokenHash(RefreshTokenService.sha256Hex(token))
                .createdAt(now)
                .expiresAt(now.plus(challengeTtl))
                .build());
        return token;
    }

    public Optional<MfaChallenge> findLiveChallenge(String rawToken, Instant now) {
        if (rawToken == null || rawToken.isBlank()) {
            return Optional.empty();
        }
        return challenges.findByTokenHash(RefreshTokenService.sha256Hex(rawToken))
                .filter(challenge -> challenge.isLiveAt(now));
    }

    // false — шаг использован или истёк: сессию не выдавать.
    @Transactional
    public boolean consumeChallenge(UUID challengeId, Instant now) {
        return challenges.markUsedIfLive(challengeId, now) == 1;
    }

    @Transactional
    public void forgetChallengesOf(UUID userId) {
        challenges.deleteAllByUserId(userId);
    }

    @Transactional
    public int deleteExpiredChallenges(Instant now) {
        int deleted = challenges.deleteAllExpiredBefore(now);
        if (deleted > 0) {
            log.info("Deleted {} expired sign-in challenge(s)", deleted);
        }
        return deleted;
    }

    // Фактор подключится после первого верного кода, до этого повторный вызов меняет секрет. Сохраняет вызывающий.
    public Enrollment startEnrollment(User user) {
        byte[] bytes = new byte[SECRET_BYTES];
        random.nextBytes(bytes);
        String secret = Totp.base32(bytes);
        user.setMfaSecret(cipher.encrypt(secret));
        user.setMfaEnabledAt(null);
        user.setMfaLastStep(null);
        return new Enrollment(secret, otpauthUri(user.getUsername(), secret));
    }

    // Пусто — код неверный, устарел или уже использован.
    public OptionalLong acceptedStep(User user, String code, Instant now) {
        if (user.getMfaSecret() == null) {
            return OptionalLong.empty();
        }
        byte[] secret = Totp.fromBase32(cipher.decrypt(user.getMfaSecret()));
        return Totp.matchingStep(secret, code, Totp.stepAt(now), user.getMfaLastStep());
    }

    // Прежние коды гаснут. В базе только BCrypt: код короткий, и быстрый хэш из утёкшей базы подобрали бы.
    @Transactional
    public List<String> issueBackupCodes(UUID userId, Instant now) {
        backupCodes.deleteAllByUserId(userId);
        List<String> codes = new ArrayList<>(BackupCodes.COUNT);
        for (int i = 0; i < BackupCodes.COUNT; i++) {
            String code = BackupCodes.generate(random);
            codes.add(code);
            backupCodes.save(MfaBackupCode.builder()
                    .userId(userId)
                    .codeHash(passwordEncoder.encode(BackupCodes.normalize(code)))
                    .createdAt(now)
                    .build());
        }
        return codes;
    }

    // До десяти сравнений BCrypt — намеренно: быстрый хэш коротких кодов легко подобрать.
    public Optional<UUID> matchingBackupCode(UUID userId, String input) {
        String normalized = BackupCodes.normalize(input);
        if (normalized == null) {
            return Optional.empty();
        }
        for (MfaBackupCode code : backupCodes.findAllByUserIdAndUsedAtIsNull(userId)) {
            if (passwordEncoder.matches(normalized, code.getCodeHash())) {
                return Optional.of(code.getId());
            }
        }
        return Optional.empty();
    }

    // false — код уже использован другим входом: сессию не выдавать.
    @Transactional
    public boolean useBackupCode(UUID codeId, Instant now) {
        return backupCodes.markUsedIfUnused(codeId, now) == 1;
    }

    public long backupCodesLeft(UUID userId) {
        return backupCodes.countByUserIdAndUsedAtIsNull(userId);
    }

    // Формат приложений-аутентификаторов: издатель и в метке, и в параметре.
    private String otpauthUri(String account, String secret) {
        String label = encode(issuer) + ":" + encode(account);
        return "otpauth://totp/" + label + "?secret=" + secret + "&issuer=" + encode(issuer)
                + "&algorithm=SHA1&digits=" + Totp.DIGITS + "&period=" + Totp.STEP_SECONDS;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
