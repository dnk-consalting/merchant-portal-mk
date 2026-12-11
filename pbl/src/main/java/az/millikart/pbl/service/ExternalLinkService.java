package az.millikart.pbl.service;

import az.millikart.common.audit.AuditAction;
import az.millikart.common.audit.AuditEntity;
import az.millikart.common.audit.AuditLogService;
import az.millikart.common.dto.PagedResponse;
import az.millikart.common.exception.BusinessException;
import az.millikart.common.exception.ConflictException;
import az.millikart.common.exception.InvalidStateException;
import az.millikart.common.exception.ResourceNotFoundException;
import az.millikart.common.exception.UnauthorizedException;
import az.millikart.common.security.Role;
import az.millikart.common.security.UserPrincipal;
import az.millikart.pbl.domain.CustomerPhone;
import az.millikart.pbl.domain.PaymentLink;
import az.millikart.pbl.domain.PaymentLinkStatus;
import az.millikart.pbl.domain.PaymentType;
import az.millikart.pbl.domain.Transaction;
import az.millikart.pbl.domain.TransactionStatus;
import az.millikart.pbl.domain.UsageType;
import az.millikart.pbl.dto.CreatePaymentLinkRequest;
import az.millikart.pbl.dto.CustomerDto;
import az.millikart.pbl.dto.ExternalLinkResponse;
import az.millikart.pbl.dto.ExternalPaymentResponse;
import az.millikart.pbl.dto.UpdatePaymentLinkRequest;
import az.millikart.pbl.exception.AcquirerUnavailableException;
import az.millikart.pbl.repository.ApiClientAccessRepository;
import az.millikart.pbl.repository.ApiClientAccessRepository.ApiClientAccess;
import az.millikart.pbl.repository.PaymentLinkRepository;
import az.millikart.pbl.repository.TransactionRepository;
import az.millikart.txpg.AcquirerDeclinedException;
import az.millikart.txpg.AcquirerUnreachableException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// Внешний API для программ мерчантов. Своих правил ссылок здесь нет: создание, отмена и опрос статуса идут через
// PaymentLinkService. Здесь — только то, чего у портала нет: клиент видит лишь созданные им ссылки, повтор создания
// по ключу возвращает ту же ссылку, чужое отвечает как несуществующее.
@Service
public class ExternalLinkService {

    private static final Logger log = LoggerFactory.getLogger(ExternalLinkService.class);

    // Коды отказов — часть контракта мерчантов: не переименовывать.
    static final String IDEMPOTENCY_KEY_REQUIRED = "IDEMPOTENCY_KEY_REQUIRED";
    static final String IDEMPOTENCY_KEY_REUSED = "IDEMPOTENCY_KEY_REUSED";
    static final String TERMINAL_NOT_ALLOWED = "TERMINAL_NOT_ALLOWED";
    static final String DMS_NOT_ALLOWED = "DMS_NOT_ALLOWED";
    static final String LINK_NOT_CANCELABLE = "LINK_NOT_CANCELABLE";
    static final String LINK_LOCKED = "LINK_LOCKED";
    static final String ACQUIRER_UNAVAILABLE = "ACQUIRER_UNAVAILABLE";

    private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final int MAX_METADATA_BYTES = 4096;
    private static final String NEW_LINK = "NEW";

    private final PaymentLinkService links;
    private final PaymentLinkRepository paymentLinkRepository;
    private final TransactionRepository transactionRepository;
    private final ApiClientAccessRepository apiClients;
    private final PaymentLinkMapper mapper;
    private final AuditLogService auditLogService;
    private final ObjectMapper objectMapper;
    // Ключи по алфавиту: порядок полей в запросе не должен менять хэш.
    private final ObjectMapper canonicalMapper;

    public ExternalLinkService(PaymentLinkService links,
                               PaymentLinkRepository paymentLinkRepository,
                               TransactionRepository transactionRepository,
                               ApiClientAccessRepository apiClients,
                               PaymentLinkMapper mapper,
                               AuditLogService auditLogService,
                               ObjectMapper objectMapper) {
        this.links = links;
        this.paymentLinkRepository = paymentLinkRepository;
        this.transactionRepository = transactionRepository;
        this.apiClients = apiClients;
        this.mapper = mapper;
        this.auditLogService = auditLogService;
        this.objectMapper = objectMapper;
        this.canonicalMapper = objectMapper.copy().configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
    }

    public record Created(ExternalLinkResponse link, boolean replayed) {
    }

    // Без транзакции: ссылку пишет PaymentLinkService в своей, а повтор ключа ловится на уникальном индексе.
    public Created create(String idempotencyKey, CreatePaymentLinkRequest request, UserPrincipal principal) {
        ApiClientAccess access = access(principal);
        if (idempotencyKey == null || !IDEMPOTENCY_KEY.matcher(idempotencyKey).matches()) {
            throw new BusinessException(IDEMPOTENCY_KEY_REQUIRED,
                    "Idempotency-Key header is required: 1 to 64 characters of A-Z, a-z, 0-9, dot, underscore, dash");
        }
        requireMetadataSize(request.metadata());
        // Терминал не из списка и несуществующий отвечают одинаково.
        if (!access.terminalIds().contains(request.terminal())) {
            auditLogService.logDenied(AuditEntity.TERMINAL, String.valueOf(request.terminal()), AuditAction.READ,
                    access.clientId(), access.companyId(),
                    "Denied: API client attempted to create a payment link on terminal " + request.terminal()
                            + " not assigned to it");
            throw new InvalidStateException(TERMINAL_NOT_ALLOWED, "Access denied to terminal: " + request.terminal());
        }

        String requestHash = requestHash(request);
        Optional<PaymentLink> earlier =
                paymentLinkRepository.findByApiClientIdAndIdempotencyKey(access.id(), idempotencyKey);
        if (earlier.isPresent()) {
            return replay(earlier.get(), requestHash);
        }

        if (request.paymentType() == PaymentType.DMS && !access.dmsLinksAllowed()) {
            auditLogService.logDenied(AuditEntity.PAYMENT_LINK, NEW_LINK, AuditAction.CREATE,
                    access.clientId(), access.companyId(),
                    "Denied: API client may not create DMS links, attempted one on terminal " + request.terminal());
            throw new InvalidStateException(DMS_NOT_ALLOWED, "You are not allowed to create DMS links");
        }
        try {
            return new Created(ExternalLinkResponse.of(links.create(request, principalOf(access),
                    new PaymentLinkService.ExternalOrigin(access.id(), idempotencyKey, requestHash))), false);
        } catch (DataIntegrityViolationException e) {
            // Тот же ключ успел занять одновременный запрос: отвечаем его ссылкой.
            PaymentLink concurrent = paymentLinkRepository.findByApiClientIdAndIdempotencyKey(access.id(), idempotencyKey)
                    .orElseThrow(() -> e);
            return replay(concurrent, requestHash);
        }
    }

    // Ссылка — в нынешнем состоянии, правила заново не проверяются. Другое тело с тем же ключом — отказ: иначе
    // ключ-константа выдавал бы первую ссылку на каждый следующий заказ.
    private Created replay(PaymentLink link, String requestHash) {
        if (!requestHash.equals(link.getRequestHash())) {
            log.warn("Idempotency key of payment link {} was sent again with a different request", link.getId());
            throw new ConflictException(IDEMPOTENCY_KEY_REUSED,
                    "Idempotency-Key was already used with a different request");
        }
        log.info("Payment link {} returned for a repeated creation request", link.getId());
        return new Created(describe(link, lastPaidAt(link.getId())), true);
    }

    @Transactional(readOnly = true)
    public ExternalLinkResponse get(UUID id, UserPrincipal principal) {
        PaymentLink link = ownLink(id, access(principal));
        return describe(link, lastPaidAt(id));
    }

    // Терминал вне списка клиента сужает выборку до пустой, а не даёт отказ.
    @Transactional(readOnly = true)
    public PagedResponse<ExternalLinkResponse> list(Integer terminal, PaymentLinkStatus status, String merchantOrderId,
                                                    Pageable pageable, UserPrincipal principal) {
        ApiClientAccess access = access(principal);
        if (access.terminalIds().isEmpty() || (terminal != null && !access.terminalIds().contains(terminal))) {
            return PagedResponse.of(new PageImpl<>(List.of(), pageable, 0), List.of());
        }
        Page<PaymentLink> page = paymentLinkRepository.searchOfApiClient(
                access.id(), access.terminalIds(), terminal, status, merchantOrderId, pageable);
        Map<UUID, Instant> paidAt = lastPaidAtByLink(page.getContent());
        return PagedResponse.of(page, page.getContent().stream()
                .map(link -> describe(link, paidAt.get(link.getId())))
                .toList());
    }

    // Без транзакции: отмену пишет PaymentLinkService под замком ссылки, занятый замок — отказ, а не откат снаружи.
    public ExternalLinkResponse cancel(UUID id, UserPrincipal principal) {
        ApiClientAccess access = access(principal);
        PaymentLink link = ownLink(id, access);
        // Повтор отмены ничего не меняет и в журнал не пишет.
        if (link.getStatus() == PaymentLinkStatus.CANCELED) {
            return describe(link, lastPaidAt(id));
        }
        if (link.getStatus() == PaymentLinkStatus.COMPLETED) {
            throw new BusinessException(LINK_NOT_CANCELABLE,
                    "payment link is COMPLETED and cannot be canceled; a payment is undone by a refund in the portal");
        }
        if (link.getStatus() == PaymentLinkStatus.SUSPENDED) {
            throw new BusinessException(LINK_NOT_CANCELABLE, "payment link is SUSPENDED because its terminal "
                    + link.getTerminalId() + " is blocked and cannot be canceled until the terminal is unblocked");
        }
        try {
            return ExternalLinkResponse.of(links.update(id,
                    new UpdatePaymentLinkRequest(null, null, null, null, null, null, PaymentLinkStatus.CANCELED),
                    principalOf(access)));
        } catch (PessimisticLockingFailureException | OptimisticLockingFailureException e) {
            throw linkLocked();
        }
    }

    @Transactional(readOnly = true)
    public PagedResponse<ExternalPaymentResponse> payments(UUID linkId, TransactionStatus status, Pageable pageable,
                                                           UserPrincipal principal) {
        ownLink(linkId, access(principal));
        Page<Transaction> page = status == null
                ? transactionRepository.findByLinkId(linkId, pageable)
                : transactionRepository.findByLinkIdAndStatus(linkId, status, pageable);
        return PagedResponse.of(page, page.getContent().stream()
                .map(payment -> ExternalPaymentResponse.of(links.mapToTransactionResponse(payment)))
                .toList());
    }

    // Без транзакции и без чтения операции до замка ссылки: опрос под замком делает PaymentLinkService. Молчание
    // эквайера — 503, а не 400 портала: программа прочла бы 400 как свою ошибку и не повторила.
    public ExternalPaymentResponse refresh(UUID paymentId, UserPrincipal principal) {
        ApiClientAccess access = access(principal);
        PaymentLink link = transactionRepository.findLinkIdById(paymentId)
                .flatMap(paymentLinkRepository::findById)
                .orElseThrow(() -> paymentNotFound(paymentId));
        if (!owns(access, link)) {
            logOutOfScope(access, AuditEntity.TRANSACTION, paymentId);
            throw paymentNotFound(paymentId);
        }
        try {
            return ExternalPaymentResponse.of(links.checkAndStatusUpdate(paymentId.toString(), principalOf(access)));
        } catch (PessimisticLockingFailureException | OptimisticLockingFailureException e) {
            throw linkLocked();
        } catch (AcquirerUnreachableException | AcquirerDeclinedException | CallNotPermittedException e) {
            log.warn("Status of payment {} not refreshed: {}", paymentId, e.getClass().getSimpleName());
            throw new AcquirerUnavailableException(ACQUIRER_UNAVAILABLE,
                    "The acquirer did not answer; the payment is unchanged. Try again in a minute.");
        }
    }

    // Клиента и его терминалы читаем из базы на каждом вызове: отзыв и снятый терминал действуют сразу. Роль
    // проверяем и здесь, хотя адрес закрыт правилом пути.
    private ApiClientAccess access(UserPrincipal principal) {
        if (UserPrincipal.getRole(principal) != Role.API_CLIENT) {
            throw new InvalidStateException("Access denied");
        }
        return apiClients.findActive(UserPrincipal.getUserId(principal)).orElseThrow(() -> {
            log.warn("Refused a token of an API client that is revoked or no longer exists");
            return new UnauthorizedException("Invalid or expired JWT token");
        });
    }

    // Право на DMS — из базы, а не из токена: снятое действует сразу.
    private static UserPrincipal principalOf(ApiClientAccess access) {
        return new UserPrincipal(access.id().toString(), access.clientId(), Role.API_CLIENT.name(),
                access.companyId(), access.dmsLinksAllowed());
    }

    // Чужая ссылка — 404, как несуществующая: API не подтверждает, что она есть.
    private PaymentLink ownLink(UUID id, ApiClientAccess access) {
        PaymentLink link = paymentLinkRepository.findById(id).orElseThrow(() -> linkNotFound(id));
        if (!owns(access, link)) {
            logOutOfScope(access, AuditEntity.PAYMENT_LINK, id);
            throw linkNotFound(id);
        }
        return link;
    }

    // Своя — созданная этим клиентом и на терминале, который у него сейчас есть.
    private static boolean owns(ApiClientAccess access, PaymentLink link) {
        return access.id().equals(link.getApiClientId()) && access.terminalIds().contains(link.getTerminalId());
    }

    // В журнал — только существующее чужое: случайный номер его не засыпает.
    private void logOutOfScope(ApiClientAccess access, String entityType, UUID id) {
        log.warn("API client asked for {} {} outside its scope; answered as not found", entityType, id);
        auditLogService.logDenied(entityType, id.toString(), AuditAction.READ, access.clientId(), access.companyId(),
                "Denied: API client asked for a resource it did not create or on a terminal not assigned to it; "
                        + "answered as not found");
    }

    private static ResourceNotFoundException linkNotFound(UUID id) {
        return new ResourceNotFoundException("Payment link not found: " + id);
    }

    private static ResourceNotFoundException paymentNotFound(UUID id) {
        return new ResourceNotFoundException("Payment not found: " + id);
    }

    private static ConflictException linkLocked() {
        return new ConflictException(LINK_LOCKED, "The resource is being changed by another request, please retry");
    }

    // Счётчик оплат — из строки ссылки: в списке запрос на каждую строку недопустим, а ответ у чтения и списка один.
    private ExternalLinkResponse describe(PaymentLink link, Instant lastPaidAt) {
        return ExternalLinkResponse.of(mapper.toResponse(link, link.getCurrentPaymentsCount(), 0, lastPaidAt));
    }

    private Instant lastPaidAt(UUID linkId) {
        return transactionRepository
                .findFirstByLinkIdAndStatusInOrderByCreatedAtDesc(linkId, TransactionStatus.PAID_STATUSES)
                .map(Transaction::getCreatedAt)
                .orElse(null);
    }

    // Один запрос на страницу. Для пустой не вызывать: IN () — ошибка SQL.
    private Map<UUID, Instant> lastPaidAtByLink(List<PaymentLink> page) {
        if (page.isEmpty()) {
            return Map.of();
        }
        Map<UUID, Instant> byLink = new HashMap<>();
        for (Object[] row : transactionRepository.findLastPaidAtByLinkIds(
                page.stream().map(PaymentLink::getId).toList(), TransactionStatus.PAID_STATUSES)) {
            byLink.put((UUID) row[0], (Instant) row[1]);
        }
        return byLink;
    }

    private void requireMetadataSize(Map<String, Object> metadata) {
        if (metadata == null) {
            return;
        }
        try {
            if (objectMapper.writeValueAsBytes(metadata).length > MAX_METADATA_BYTES) {
                throw new BusinessException("metadata must be at most " + MAX_METADATA_BYTES + " bytes");
            }
        } catch (JsonProcessingException e) {
            throw new BusinessException("Invalid request payload format or parameter value");
        }
    }

    // Сравниваются значения полей, а не текст запроса: сумма — числом, телефон — приведённым, пропущенное поле равно
    // null.
    private String requestHash(CreatePaymentLinkRequest request) {
        CustomerDto customer = request.customer();
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("merchantOrderId", request.merchantOrderId());
        canonical.put("terminal", request.terminal());
        canonical.put("amount", request.amount().stripTrailingZeros().toPlainString());
        canonical.put("currency", request.currency());
        canonical.put("description", request.description());
        canonical.put("customerName", customer != null ? customer.fullName() : null);
        canonical.put("customerEmail", customer != null ? customer.email() : null);
        canonical.put("customerPhone", customer != null && customer.phone() != null
                ? CustomerPhone.normalize(customer.phone()).orElse(customer.phone())
                : null);
        canonical.put("paymentType", request.paymentType().name());
        canonical.put("usageType", request.usageType().name());
        canonical.put("maxPayments", request.usageType() == UsageType.MULTIPLE ? request.maxPayments() : null);
        canonical.put("expiresAt", request.expiresAt() != null ? request.expiresAt().toString() : null);
        canonical.put("metadata", request.metadata());
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonicalMapper.writeValueAsString(canonical).getBytes(StandardCharsets.UTF_8)));
        } catch (JsonProcessingException e) {
            throw new BusinessException("Invalid request payload format or parameter value");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available in this JVM", e);
        }
    }
}
