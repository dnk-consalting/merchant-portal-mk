package az.millikart.auth.service;

import az.millikart.auth.domain.ApiClient;
import az.millikart.auth.domain.User;
import az.millikart.auth.dto.ApiClientResponse;
import az.millikart.auth.dto.ApiClientSecretResponse;
import az.millikart.auth.dto.CreateApiClientRequest;
import az.millikart.auth.dto.UpdateApiClientRequest;
import az.millikart.auth.repository.ApiClientRepository;
import az.millikart.auth.repository.ApiClientTerminalRepository;
import az.millikart.auth.repository.CompanyRepository;
import az.millikart.auth.repository.UserRepository;
import az.millikart.auth.repository.UserTerminalRepository;
import az.millikart.auth.security.ApiClientSecrets;
import az.millikart.common.audit.AuditAction;
import az.millikart.common.audit.AuditEntity;
import az.millikart.common.audit.AuditEvent;
import az.millikart.common.audit.AuditLogService;
import az.millikart.common.dto.PagedResponse;
import az.millikart.common.exception.BusinessException;
import az.millikart.common.exception.InvalidStateException;
import az.millikart.common.exception.ResourceNotFoundException;
import az.millikart.common.security.Role;
import az.millikart.common.security.UserPrincipal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// Клиенты внешнего API: выпуск, правка, новый секрет, отзыв. Только SYSTEM_ADMIN. Секрет и его хэш в лог, журнал и
// обычные ответы не попадают: секрет отдаётся один раз, при выпуске и при замене.
@Service
public class ApiClientService {

    private static final Logger log = LoggerFactory.getLogger(ApiClientService.class);

    private static final String COMPANY_DELETED = "DELETED";
    private static final String USER_ACTIVE = "ACTIVE";
    // Для отказа в заведении: клиента ещё нет.
    private static final String NEW = "NEW";
    private static final String ALL = "ALL";

    // Уникальный хвост: иначе клиент попадёт на две страницы или ни на одну.
    private static final Sort NEWEST_FIRST = Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"));

    private final ApiClientRepository apiClients;
    private final ApiClientTerminalRepository clientTerminals;
    private final UserTerminalRepository terminals;
    private final CompanyRepository companyRepository;
    private final UserRepository userRepository;
    private final AuditLogService auditLogService;
    private final ApplicationEventPublisher eventPublisher;

    public ApiClientService(ApiClientRepository apiClients,
                            ApiClientTerminalRepository clientTerminals,
                            UserTerminalRepository terminals,
                            CompanyRepository companyRepository,
                            UserRepository userRepository,
                            AuditLogService auditLogService,
                            ApplicationEventPublisher eventPublisher) {
        this.apiClients = apiClients;
        this.clientTerminals = clientTerminals;
        this.terminals = terminals;
        this.companyRepository = companyRepository;
        this.userRepository = userRepository;
        this.auditLogService = auditLogService;
        this.eventPublisher = eventPublisher;
    }

    @Transactional
    public ApiClientSecretResponse create(CreateApiClientRequest request, UserPrincipal principal) {
        requireAdmin(principal, AuditAction.CREATE, NEW);

        String name = request.name().trim();
        String companyId = request.companyId().trim();
        if (!companyRepository.existsByIdAndStatusNot(companyId, COMPANY_DELETED)) {
            throw new BusinessException("Company not found");
        }
        List<Integer> terminalIds = normalizedTerminals(request.terminalIds());
        requireCompanyTerminals(terminalIds, companyId);

        String secret = ApiClientSecrets.newSecret();
        Instant now = Instant.now();
        ApiClient client = ApiClient.builder()
                .clientId(ApiClientSecrets.newClientId())
                .secretHash(RefreshTokenService.sha256Hex(secret))
                .name(name)
                .companyId(companyId)
                .dmsLinksAllowed(Boolean.TRUE.equals(request.dmsLinksAllowed()))
                .status(ApiClient.STATUS_ACTIVE)
                .createdBy(UserPrincipal.getUsername(principal))
                .createdAt(now)
                .secretChangedAt(now)
                .build();
        // saveAndFlush обязателен: терминалы пишутся мимо Hibernate, и без строки клиента упадёт внешний ключ.
        client = apiClients.saveAndFlush(client);
        clientTerminals.replace(client.getId(), terminalIds);

        eventPublisher.publishEvent(AuditEvent.of(AuditEntity.API_CLIENT, client.getClientId(), AuditAction.CREATE,
                UserPrincipal.getUsername(principal), companyId,
                "Issued API client \"" + name + "\" for company " + companyId + " with terminals " + terminalIds
                        + (client.isDmsLinksAllowed() ? ", DMS links allowed" : "")));
        log.info("API client {} issued for company {}", client.getClientId(), companyId);
        return new ApiClientSecretResponse(toResponse(client, terminalIds), secret);
    }

    @Transactional(readOnly = true)
    public PagedResponse<ApiClientResponse> list(Pageable pageable, String companyId, UserPrincipal principal) {
        requireAdmin(principal, AuditAction.LIST, ALL);

        Pageable sorted = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), NEWEST_FIRST);
        Page<ApiClient> page = companyId == null
                ? apiClients.findAll(sorted)
                : apiClients.findByCompanyId(companyId, sorted);

        // Один запрос на страницу, а не на строку.
        Map<UUID, List<Integer>> terminalsByClient = page.getContent().isEmpty()
                ? Map.of()
                : clientTerminals.terminalIdsOf(page.getContent().stream().map(ApiClient::getId).toList());
        return PagedResponse.of(page, page.getContent().stream()
                .map(client -> toResponse(client, terminalsByClient.getOrDefault(client.getId(), List.of())))
                .toList());
    }

    @Transactional(readOnly = true)
    public ApiClientResponse get(UUID id, UserPrincipal principal) {
        requireAdmin(principal, AuditAction.READ, id.toString());
        ApiClient client = find(id);
        return toResponse(client, clientTerminals.terminalIdsOf(client.getId()));
    }

    @Transactional
    public ApiClientResponse update(UUID id, UpdateApiClientRequest request, UserPrincipal principal) {
        requireAdmin(principal, AuditAction.UPDATE, id.toString());
        ApiClient client = find(id);
        requireNotRevoked(client);

        List<String> changes = new ArrayList<>();
        if (request.name() != null) {
            String name = request.name().trim();
            if (name.isEmpty()) {
                throw new BusinessException("Name is required");
            }
            if (!name.equals(client.getName())) {
                changes.add("name \"" + client.getName() + "\" -> \"" + name + "\"");
                client.setName(name);
            }
        }
        List<Integer> current = clientTerminals.terminalIdsOf(client.getId());
        List<Integer> terminalIds = current;
        if (request.terminalIds() != null) {
            terminalIds = normalizedTerminals(request.terminalIds());
            requireCompanyTerminals(terminalIds, client.getCompanyId());
            if (!terminalIds.equals(current)) {
                changes.add("terminals " + current + " -> " + terminalIds);
                clientTerminals.replace(client.getId(), terminalIds);
            }
        }
        if (request.dmsLinksAllowed() != null && request.dmsLinksAllowed() != client.isDmsLinksAllowed()) {
            changes.add(request.dmsLinksAllowed() ? "DMS links allowed" : "DMS links forbidden");
            client.setDmsLinksAllowed(request.dmsLinksAllowed());
        }

        // Правка без изменений в журнал не идёт.
        if (!changes.isEmpty()) {
            apiClients.save(client);
            eventPublisher.publishEvent(AuditEvent.of(AuditEntity.API_CLIENT, client.getClientId(), AuditAction.UPDATE,
                    UserPrincipal.getUsername(principal), client.getCompanyId(),
                    "Changed " + String.join("; ", changes)));
            log.info("API client {} updated", client.getClientId());
        }
        return toResponse(client, terminalIds);
    }

    // Прежний секрет перестаёт давать токены сразу; выданный токен доживает свой срок.
    @Transactional
    public ApiClientSecretResponse replaceSecret(UUID id, UserPrincipal principal) {
        requireAdmin(principal, AuditAction.SECRET_CHANGE, id.toString());
        ApiClient client = find(id);
        requireNotRevoked(client);

        String secret = ApiClientSecrets.newSecret();
        client.setSecretHash(RefreshTokenService.sha256Hex(secret));
        client.setSecretChangedAt(Instant.now());
        apiClients.save(client);

        eventPublisher.publishEvent(AuditEvent.of(AuditEntity.API_CLIENT, client.getClientId(),
                AuditAction.SECRET_CHANGE, UserPrincipal.getUsername(principal), client.getCompanyId(),
                "Secret replaced; the previous one gives no token"));
        log.info("Secret of API client {} replaced", client.getClientId());
        return new ApiClientSecretResponse(toResponse(client, clientTerminals.terminalIdsOf(client.getId())), secret);
    }

    // Повтор по отозванному клиенту — тот же ответ без записи в журнал.
    @Transactional
    public ApiClientResponse revoke(UUID id, UserPrincipal principal) {
        requireAdmin(principal, AuditAction.BLOCK, id.toString());
        ApiClient client = find(id);

        if (client.isActive()) {
            client.setStatus(ApiClient.STATUS_REVOKED);
            client.setRevokedAt(Instant.now());
            apiClients.save(client);
            eventPublisher.publishEvent(AuditEvent.of(AuditEntity.API_CLIENT, client.getClientId(), AuditAction.BLOCK,
                    UserPrincipal.getUsername(principal), client.getCompanyId(),
                    "Revoked API client \"" + client.getName() + "\"; it gets no new token"));
            log.info("API client {} revoked", client.getClientId());
        }
        return toResponse(client, clientTerminals.terminalIdsOf(client.getId()));
    }

    private ApiClient find(UUID id) {
        return apiClients.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("API client not found: " + id));
    }

    private static void requireNotRevoked(ApiClient client) {
        if (!client.isActive()) {
            throw new BusinessException("API client is revoked and cannot be changed; issue a new one");
        }
    }

    // Роль проверять до поиска клиента: остальным ролям незачем знать, есть ли такой.
    private void requireAdmin(UserPrincipal principal, String action, String entityId) {
        if (UserPrincipal.getRole(principal) != Role.SYSTEM_ADMIN) {
            auditLogService.logDenied(AuditEntity.API_CLIENT, entityId, action,
                    UserPrincipal.getUsername(principal), UserPrincipal.getCompanyId(principal),
                    "Denied: role " + UserPrincipal.getRawRole(principal) + " attempted " + action
                            + " of an API client");
            throw new InvalidStateException("Access denied");
        }
        // Сверяем с базой: токен живёт до 15 минут после блокировки, и заблокированный выпустил бы себе ключ.
        User actor = parseUuid(UserPrincipal.getUserId(principal)).flatMap(userRepository::findById).orElse(null);
        if (actor != null && !USER_ACTIVE.equals(actor.getStatus())) {
            auditLogService.logDenied(AuditEntity.API_CLIENT, entityId, action,
                    UserPrincipal.getUsername(principal), UserPrincipal.getCompanyId(principal),
                    "Denied: actor account is " + actor.getStatus());
            throw new InvalidStateException("Access denied");
        }
    }

    private static Optional<UUID> parseUuid(String value) {
        if (value == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(value));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    // Без повторов и по возрастанию, чтобы сравнивать с назначенными.
    private static List<Integer> normalizedTerminals(List<Integer> terminalIds) {
        return terminalIds == null ? List.of() : List.copyOf(new TreeSet<>(terminalIds));
    }

    // Пустой список — не «все терминалы компании», а отказ. Чужой номер называем: администратор мог ошибиться.
    private void requireCompanyTerminals(List<Integer> terminalIds, String companyId) {
        if (terminalIds.isEmpty()) {
            throw new BusinessException("An API client needs at least one terminal");
        }
        Set<Integer> owned = terminals.ownedByCompany(companyId, terminalIds);
        List<Integer> foreign = terminalIds.stream().filter(id -> !owned.contains(id)).toList();
        if (!foreign.isEmpty()) {
            throw new BusinessException("Terminals " + foreign + " do not belong to company " + companyId);
        }
    }

    private static ApiClientResponse toResponse(ApiClient client, List<Integer> terminalIds) {
        return new ApiClientResponse(
                client.getId(),
                client.getClientId(),
                client.getName(),
                client.getCompanyId(),
                client.getStatus(),
                client.isDmsLinksAllowed(),
                terminalIds,
                client.getCreatedBy(),
                client.getCreatedAt(),
                client.getSecretChangedAt(),
                client.getRevokedAt()
        );
    }
}
