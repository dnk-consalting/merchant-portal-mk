package az.millikart.auth.service;

import az.millikart.auth.domain.ApiClient;
import az.millikart.auth.dto.ApiTokenRequest;
import az.millikart.auth.dto.ApiTokenResponse;
import az.millikart.auth.exception.AuthErrorCode;
import az.millikart.auth.repository.ApiClientRepository;
import az.millikart.auth.security.LoginRateLimiter;
import az.millikart.common.audit.AuditAction;
import az.millikart.common.audit.AuditEntity;
import az.millikart.common.audit.AuditLogService;
import az.millikart.common.exception.UnauthorizedException;
import az.millikart.common.security.JwtProvider;
import az.millikart.common.security.Role;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

// Меняет clientId и секрет клиента внешнего API на обычный access-токен. Сессии и refresh-токена нет: за новым
// токеном клиент приходит так же.
@Service
public class ApiClientTokenService {

    private static final Logger log = LoggerFactory.getLogger(ApiClientTokenService.class);

    // Один ответ на незнакомый clientId, неверный секрет и отозванного клиента.
    private static final String INVALID_CLIENT = "Invalid client credentials";
    private static final String TOKEN_TYPE = "Bearer";

    private final ApiClientRepository apiClients;
    private final LoginRateLimiter rateLimiter;
    private final JwtProvider jwtProvider;
    private final AuditLogService auditLogService;

    public ApiClientTokenService(ApiClientRepository apiClients,
                                 LoginRateLimiter rateLimiter,
                                 JwtProvider jwtProvider,
                                 AuditLogService auditLogService) {
        this.apiClients = apiClients;
        this.rateLimiter = rateLimiter;
        this.jwtProvider = jwtProvider;
        this.auditLogService = auditLogService;
    }

    // Лимит адреса общий со входом. Клиента неверный секрет не блокирует: clientId не секрет, и блокировкой любой
    // остановил бы чужую интеграцию.
    public ApiTokenResponse issue(ApiTokenRequest request, String clientIp) {
        String clientId = request.clientId().trim();
        // Логин в лимит не передаём: запросы токена одного клиента с нескольких серверов не должны ждать друг друга.
        try (LoginRateLimiter.Attempt ignored = rateLimiter.begin(clientIp, null)) {
            ApiClient client = apiClients.findByClientId(clientId).orElse(null);
            if (client == null) {
                throw refused(clientIp, clientId, null, "unknown client");
            }
            // Не equals: хэш подобрали бы посимвольно по времени ответа.
            byte[] presented = RefreshTokenService.sha256Hex(request.clientSecret()).getBytes(StandardCharsets.UTF_8);
            if (!MessageDigest.isEqual(presented, client.getSecretHash().getBytes(StandardCharsets.UTF_8))) {
                throw refused(clientIp, clientId, client.getCompanyId(), "wrong secret");
            }
            if (!client.isActive()) {
                throw refused(clientIp, clientId, client.getCompanyId(), "client is " + client.getStatus());
            }

            rateLimiter.clearFailuresOf(clientIp, clientId);
            String token = jwtProvider.generateToken(
                    client.getId().toString(),
                    client.getClientId(),
                    Role.API_CLIENT.name(),
                    client.getCompanyId(),
                    client.isDmsLinksAllowed());
            // Выданный токен в журнал не идёт, как и обновление сессии пользователя: это каждые 15 минут.
            log.debug("Token issued to API client {}", clientId);
            return new ApiTokenResponse(token, TOKEN_TYPE, jwtProvider.getExpirationMs() / 1000);
        }
    }

    // В журнал — только причина отказа, без секрета.
    private UnauthorizedException refused(String clientIp, String clientId, String companyId, String reason) {
        // Одна запись о лимите за окно: иначе перебор нагружал бы базу.
        if (rateLimiter.recordFailure(clientIp, clientId)) {
            auditLogService.logDenied(AuditEntity.AUTH, clientId, AuditAction.RATE_LIMIT, clientId, null,
                    "Address reached the failed-login limit; further attempts refused for the window");
        }
        auditLogService.logDenied(AuditEntity.AUTH, clientId, AuditAction.LOGIN, clientId, companyId,
                "Token refused: " + reason);
        log.warn("Token refused for API client {}: {}", clientId, reason);
        return new UnauthorizedException(AuthErrorCode.INVALID_CLIENT.name(), INVALID_CLIENT);
    }
}
