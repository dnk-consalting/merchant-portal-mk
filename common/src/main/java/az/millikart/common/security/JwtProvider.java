package az.millikart.common.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Date;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;

import lombok.Getter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class JwtProvider {

    // HS256 нужен ключ не короче 256 бит.
    private static final int MIN_SECRET_BYTES = 32;

    // Хэш ключа, утёкшего в git. Сам ключ сюда не писать.
    private static final String COMPROMISED_SECRET_SHA256 =
            "d29195138e093fd14e29672b4e8dce022359291148322fa3aa93c48a08ed5409";

    private static final String HOW_TO_FIX = """
            How to fix:
              1. Generate a key:  openssl rand -base64 48
              2. Export it before starting the service:  export JWT_SECRET='<generated value>'
              3. Use the SAME value for all four services (auth, directory, pbl, ecom) — tokens issued
                 by auth are verified by the others, and a mismatch rejects every request as 401.
            The key is read from the JWT_SECRET environment variable (property pbl.security.jwt.secret).
            Never commit it: put it in the environment only, see .env.example.""";

    // Право создавать DMS-ссылки.
    public static final String DMS_LINKS_CLAIM = "dmsLinks";

    private final Key signingKey;
    // Отсюда берётся expiresIn в ответе входа, чтобы совпадал с токеном.
    @Getter
    private final long expirationMs;

    public JwtProvider(
            @Value("${pbl.security.jwt.secret}") String secret,
            @Value("${pbl.security.jwt.expiration-ms:86400000}") long expirationMs) {
        validateSecret(secret);
        this.signingKey = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.expirationMs = expirationMs;
    }

    // Со слабым ключом можно подделать токен SYSTEM_ADMIN, поэтому сервис не стартует. Значение по умолчанию не
    // заводить, ключ не логировать.
    private static void validateSecret(String secret) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException(
                    "JWT signing secret is not set. The service cannot start without it.\n" + HOW_TO_FIX);
        }
        int length = secret.getBytes(StandardCharsets.UTF_8).length;
        if (length < MIN_SECRET_BYTES) {
            throw new IllegalStateException(
                    "JWT signing secret is too short: " + length + " bytes, HS256 requires at least "
                            + MIN_SECRET_BYTES + ".\n" + HOW_TO_FIX);
        }
        if (COMPROMISED_SECRET_SHA256.equals(sha256Hex(secret))) {
            throw new IllegalStateException(
                    "JWT signing secret is the key that leaked into this repository's git history. "
                            + "It is public: anyone with the repository can sign a token with role SYSTEM_ADMIN "
                            + "and any companyId. Rotate it — this value must never be used again.\n" + HOW_TO_FIX);
        }
    }

    private static String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available in this JVM", e);
        }
    }

    // Для тестов: токен без права создавать DMS-ссылки.
    public String generateToken(String userId, String username, String role, String companyId) {
        return generateToken(userId, username, role, companyId, false);
    }

    public String generateToken(String userId, String username, String role, String companyId,
                                boolean dmsLinksAllowed) {
        Date now = new Date();
        Date expiryDate = new Date(now.getTime() + expirationMs);

        Map<String, Object> claims = new HashMap<>();
        claims.put("userId", userId);
        claims.put("role", role);
        if (companyId != null) {
            claims.put("companyId", companyId);
        }
        claims.put(DMS_LINKS_CLAIM, dmsLinksAllowed);

        return Jwts.builder()
                .setClaims(claims)
                .setSubject(username)
                .setIssuedAt(now)
                .setExpiration(expiryDate)
                .signWith(signingKey, SignatureAlgorithm.HS256)
                .compact();
    }

    public Claims validateAndGetClaims(String token) {
        return Jwts.parserBuilder()
                .setSigningKey(signingKey)
                .build()
                .parseClaimsJws(token)
                .getBody();
    }
}
