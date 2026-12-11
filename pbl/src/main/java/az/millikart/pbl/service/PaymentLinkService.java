package az.millikart.pbl.service;

import az.millikart.pbl.domain.CustomerPhone;
import java.util.function.Supplier;
import az.millikart.common.exception.ConflictException;
import az.millikart.pbl.repository.MoneyOperationAttemptRepository;
import az.millikart.common.money.MoneyActionRoles;
import az.millikart.common.money.OperationActions;
import az.millikart.pbl.domain.PaymentType;
import az.millikart.pbl.domain.MoneyOperationAttempt;
import az.millikart.pbl.domain.PaymentLink;
import az.millikart.pbl.domain.PaymentLinkStatus;
import az.millikart.pbl.domain.Terminal;
import az.millikart.pbl.domain.Transaction;
import az.millikart.pbl.domain.TransactionRefund;
import az.millikart.pbl.domain.TransactionStatus;
import az.millikart.pbl.domain.UsageType;
import az.millikart.pbl.dto.CompleteDmsRequest;
import az.millikart.pbl.dto.CreatePaymentLinkRequest;
import az.millikart.pbl.dto.CustomerDto;
import az.millikart.common.dto.PagedResponse;
import az.millikart.pbl.dto.PaymentLinkResponse;
import az.millikart.pbl.dto.PaymentLinkSummaryResponse;
import az.millikart.pbl.dto.PaymentReceiptView;
import az.millikart.pbl.dto.RefundRequest;
import az.millikart.pbl.dto.RefundResponse;
import az.millikart.pbl.dto.TransactionResponse;
import az.millikart.pbl.dto.UpdatePaymentLinkRequest;
import az.millikart.common.audit.AuditAction;
import az.millikart.common.audit.AuditEntity;
import az.millikart.common.audit.AuditEvent;
import az.millikart.common.audit.AuditLogService;
import az.millikart.common.exception.BusinessException;
import az.millikart.common.exception.InvalidStateException;
import az.millikart.common.exception.PaymentOutcomeUnknownException;
import az.millikart.common.exception.ResourceNotFoundException;

import az.millikart.txpg.AcquiringClient;
import az.millikart.txpg.ProviderCredentials;
import az.millikart.pbl.provider.ProviderDeclineReason;
import az.millikart.pbl.provider.ProviderOrderDetails;
import az.millikart.pbl.provider.ProviderOrderDetails.TransactionFacts;
import az.millikart.pbl.provider.ProviderOrderStatus;
import az.millikart.pbl.provider.ProviderOrderStatus.ProviderOrderOutcome;
import az.millikart.txpg.ProviderPayloads;
import az.millikart.txpg.dto.MoneyOperationResult;
import az.millikart.pbl.repository.PaymentLinkRepository;
import az.millikart.pbl.repository.TerminalRepository;
import az.millikart.pbl.repository.TransactionRefundRepository;
import az.millikart.pbl.repository.TransactionRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import az.millikart.common.security.Role;
import az.millikart.common.security.UserPrincipal;

@Service
public class PaymentLinkService {

    private static final Logger log = LoggerFactory.getLogger(PaymentLinkService.class);

    // О странном статусе пишем WARN один раз: сверка спрашивает его каждые 2 минуты.
    private static final int NOTICED_STATUSES_CEILING = 10_000;
    private final Map<UUID, String> noticedProviderStatuses = new ConcurrentHashMap<>();

    // У новой ссылки номера ещё нет.
    private static final String NEW_LINK = "NEW";

    private final PaymentLinkRepository paymentLinkRepository;
    private final TransactionRepository transactionRepository;
    private final TransactionRefundRepository transactionRefundRepository;
    private final MoneyOperationAttemptRepository attemptRepository;
    private final TerminalRepository terminalRepository;
    private final PaymentReceipts paymentReceipts;
    private final TerminalScope terminalScope;
    private final StatusChangeAudit statusChanges;
    private final AcquiringClient acquiringClient;
    private final ProviderCredentialsService providerCredentials;
    private final PaymentLinkMapper mapper;
    private final AuditLogService auditLogService;
    private final ApplicationEventPublisher eventPublisher;
    private final TransactionTemplate txTemplate;
    private final String baseUrl;
    private final Duration defaultLinkTtl;
    private final Duration maxLinkTtl;

    public PaymentLinkService(PaymentLinkRepository paymentLinkRepository,
                               TransactionRepository transactionRepository,
                               TransactionRefundRepository transactionRefundRepository,
                               MoneyOperationAttemptRepository attemptRepository,
                               TerminalRepository terminalRepository,
                               AcquiringClient acquiringClient,
                               ProviderCredentialsService providerCredentials,
                               PaymentLinkMapper mapper,
                               AuditLogService auditLogService,
                               ApplicationEventPublisher eventPublisher,
                               PlatformTransactionManager transactionManager,
                               PaymentReceipts paymentReceipts,
                               TerminalScope terminalScope,
                               StatusChangeAudit statusChanges,
                               @Value("${pbl.base-url}") String baseUrl,
                               @Value("${pbl.link.default-ttl}") Duration defaultLinkTtl,
                               @Value("${pbl.link.max-ttl}") Duration maxLinkTtl) {
        this.paymentLinkRepository = paymentLinkRepository;
        this.transactionRepository = transactionRepository;
        this.transactionRefundRepository = transactionRefundRepository;
        this.attemptRepository = attemptRepository;
        this.terminalRepository = terminalRepository;
        this.acquiringClient = acquiringClient;
        this.providerCredentials = providerCredentials;
        this.mapper = mapper;
        this.auditLogService = auditLogService;
        this.eventPublisher = eventPublisher;
        this.txTemplate = new TransactionTemplate(transactionManager);
        this.paymentReceipts = paymentReceipts;
        this.terminalScope = terminalScope;
        this.statusChanges = statusChanges;
        this.baseUrl = baseUrl;
        this.defaultLinkTtl = defaultLinkTtl;
        this.maxLinkTtl = maxLinkTtl;
    }

    public PaymentLinkResponse create(CreatePaymentLinkRequest request, UserPrincipal principal) {
        return create(request, principal, null);
    }

    // origin — только у ссылки внешнего API. Повтор ключа клиента роняет вставку на уникальном индексе: его
    // разбирает вызывающий.
    PaymentLinkResponse create(CreatePaymentLinkRequest request, UserPrincipal principal, ExternalOrigin origin) {
        log.info("Request to create payment link: merchantOrderId={}, terminal={}, amount={}, currency={}",
                request.merchantOrderId(), request.terminal(), request.amount(), request.currency());

        String terminalCompanyId = validateAccess(request.terminal(), principal, LINK_WRITE_ROLES).getCompanyId();

        // На заблокированном терминале ссылка не откроется.
        Terminal terminal = terminalRepository.findById(request.terminal())
                .orElseThrow(() -> new ResourceNotFoundException("Terminal not found: " + request.terminal()));
        if (terminal.isBlocked()) {
            log.warn("Refusing to create a payment link on blocked terminal {}", request.terminal());
            throw new BusinessException("terminal " + request.terminal()
                    + " is blocked and cannot take new payments; unblock it or use another terminal");
        }
        // Запрет DMS — только для новых ссылок: уже созданные открываются и списываются.
        if (request.paymentType() == PaymentType.DMS) {
            if (UserPrincipal.getRole(principal) != Role.SYSTEM_ADMIN && !UserPrincipal.isDmsLinksAllowed(principal)) {
                log.warn("Refusing a DMS link on terminal {}: the user may not create DMS links", request.terminal());
                auditLogService.logDenied(AuditEntity.PAYMENT_LINK, NEW_LINK, AuditAction.CREATE,
                        UserPrincipal.getUsername(principal), UserPrincipal.getCompanyId(principal),
                        "Denied: user may not create DMS links, attempted one on terminal " + request.terminal());
                throw new InvalidStateException("You are not allowed to create DMS links");
            }
            if (!terminal.isDmsAllowed()) {
                log.warn("Refusing a DMS link on terminal {}: DMS links are forbidden on it", request.terminal());
                throw new BusinessException("DMS links are not allowed on terminal " + request.terminal()
                        + "; create an SMS link or ask the system administrator to allow DMS on the terminal");
            }
        }
        // Без логина компании и номера терминала ссылка не откроется.
        providerCredentials.forTerminal(terminal);
        providerCredentials.terminalRidOf(terminal);

        CustomerDto customer = request.customer();
        requireCustomerAllowed(request.usageType(), customer);
        String customerPhone = normalizedPhone(customer);
        String providerRef = "RID-" + java.util.UUID.randomUUID().toString().substring(0, 8).toUpperCase();

        // Срок обязателен: без него планировщик не найдёт просроченную ссылку.
        Instant createdAt = Instant.now();
        Instant expiresAt = request.expiresAt() != null
                ? validateExpiresAt(request.expiresAt(), createdAt)
                : createdAt.plus(defaultLinkTtl);
        log.debug("Payment link will expire at {} ({})", expiresAt,
                request.expiresAt() != null ? "requested by the merchant" : "default TTL " + defaultLinkTtl);

        PaymentLink link = PaymentLink.builder()
                .providerReference(providerRef)
                .merchantOrderId(request.merchantOrderId())
                .terminalId(request.terminal())
                .amount(request.amount())
                .currency(request.currency())
                .description(request.description())
                .customerName(customer != null ? customer.fullName() : null)
                .customerEmail(customer != null ? customer.email() : null)
                .customerPhone(customerPhone)
                .paymentType(request.paymentType())
                .usageType(request.usageType())
                .maxPayments(request.usageType() == UsageType.MULTIPLE ? request.maxPayments() : null)
                .currentPaymentsCount(0)
                .status(PaymentLinkStatus.ACTIVE)
                .metadata(request.metadata())
                .expiresAt(expiresAt)
                .apiClientId(origin != null ? origin.apiClientId() : null)
                .idempotencyKey(origin != null ? origin.idempotencyKey() : null)
                .requestHash(origin != null ? origin.requestHash() : null)
                .build();

        PaymentLink saved = txTemplate.execute(status -> paymentLinkRepository.saveAndFlush(link));

        // Транзакция уже закрыта, поэтому событие запишется сразу.
        eventPublisher.publishEvent(AuditEvent.of(AuditEntity.PAYMENT_LINK, saved.getId().toString(), AuditAction.CREATE,
                UserPrincipal.getUsername(principal), terminalCompanyId,
                "Created " + saved.getUsageType() + " " + saved.getPaymentType() + " link for "
                        + saved.getAmount() + " " + saved.getCurrency() + " on terminal "
                        + saved.getTerminalId() + ", expires " + saved.getExpiresAt()));

        log.info("Payment link created successfully with ID: {} and provider reference: {}", saved.getId(), providerRef);
        return mapper.toResponse(saved, 0, 0, null);
    }

    // Кто создал ссылку по внешнему API и с каким ключом идемпотентности.
    record ExternalOrigin(UUID apiClientId, String idempotencyKey, String requestHash) {
    }

    // С такими попытками сумму менять нельзя: плательщик уже видел цену. Новый статус, запрещающий правку, добавить
    // сюда.
    private static final Set<TransactionStatus> AMOUNT_LOCKING_STATUSES = EnumSet.of(
            TransactionStatus.PENDING,
            TransactionStatus.AUTHORIZED,
            TransactionStatus.SUCCESS,
            TransactionStatus.PARTIALLY_REFUNDED,
            TransactionStatus.REFUNDED);

    // Только для счётчика возвратов: место в лимите они не освобождают. В список ссылок не добавлять: запрос на каждую
    // строку.
    private static final Set<TransactionStatus> REFUNDED_STATUSES = EnumSet.of(
            TransactionStatus.REFUNDED,
            TransactionStatus.PARTIALLY_REFUNDED);

    // Возвращённые платежи тоже считаются использованием.
    private long usedCount(UUID linkId) {
        return transactionRepository.countByLinkIdAndStatusIn(linkId, TransactionStatus.PAID_STATUSES);
    }

    private int refundedCount(UUID linkId) {
        return (int) transactionRepository.countByLinkIdAndStatusIn(linkId, REFUNDED_STATUSES);
    }

    // Только для одной ссылки; для списка — lastPaidAtByLink.
    private Instant lastPaidAt(UUID linkId) {
        return transactionRepository
                .findFirstByLinkIdAndStatusInOrderByCreatedAtDesc(linkId, TransactionStatus.PAID_STATUSES)
                .map(Transaction::getCreatedAt)
                .orElse(null);
    }

    // Один запрос на страницу. Для пустой не вызывать: IN () — ошибка SQL.
    private Map<UUID, Instant> lastPaidAtByLink(List<PaymentLink> links) {
        if (links.isEmpty()) {
            return Collections.emptyMap();
        }
        List<UUID> ids = links.stream().map(PaymentLink::getId).toList();
        Map<UUID, Instant> byLink = new HashMap<>();
        for (Object[] row : transactionRepository.findLastPaidAtByLinkIds(ids, TransactionStatus.PAID_STATUSES)) {
            byLink.put((UUID) row[0], (Instant) row[1]);
        }
        return byLink;
    }

    // Разрешённые ручные переходы. CANCELED → ACTIVE — только со сроком впереди; SUSPENDED меняет лишь блокировка
    // терминала.
    private static final Map<PaymentLinkStatus, Set<PaymentLinkStatus>> ALLOWED_STATUS_TRANSITIONS = Map.of(
            PaymentLinkStatus.ACTIVE, EnumSet.of(PaymentLinkStatus.CANCELED),
            PaymentLinkStatus.EXPIRED, EnumSet.of(PaymentLinkStatus.CANCELED),
            PaymentLinkStatus.CANCELED, EnumSet.of(PaymentLinkStatus.ACTIVE),
            PaymentLinkStatus.COMPLETED, EnumSet.noneOf(PaymentLinkStatus.class),
            PaymentLinkStatus.SUSPENDED, EnumSet.noneOf(PaymentLinkStatus.class));

    // Под замком ссылки: иначе сумму поменяют, пока плательщику заводят заказ по старой.
    @Transactional
    public PaymentLinkResponse update(UUID id, UpdatePaymentLinkRequest request, UserPrincipal principal) {
        log.debug("Request to update payment link {}", id);
        PaymentLink link = paymentLinkRepository.findWithLockById(id)
                .orElseThrow(() -> {
                    log.warn("Payment link not found: {}", id);
                    return new ResourceNotFoundException("Payment link not found: " + id);
                });

        String terminalCompanyId = validateAccess(link.getTerminalId(), principal, LINK_WRITE_ROLES).getCompanyId();
        PaymentLinkStatus statusBefore = link.getStatus();

        long usedCount = usedCount(id);

        // Все изменения — одной записью журнала.
        List<String> changes = new ArrayList<>();

        // Та же сумма — не правка: запрос может прислать объект целиком.
        if (request.amount() != null && request.amount().compareTo(link.getAmount()) != 0) {
            if (transactionRepository.existsByLinkIdAndStatusIn(id, AMOUNT_LOCKING_STATUSES)) {
                log.warn("Refusing to change the amount of link {}: it already has payment attempts", id);
                throw new BusinessException(
                        "payment link already has payments, its amount cannot be changed; create a new link instead");
            }
            changes.add("amount " + link.getAmount() + " -> " + request.amount());
            link.setAmount(request.amount());
        }
        if (request.description() != null && !request.description().equals(link.getDescription())) {
            changes.add("description");
            link.setDescription(request.description());
        }
        if (request.customer() != null) {
            CustomerDto customer = request.customer();
            requireCustomerAllowed(link.getUsageType(), customer);
            String phone = normalizedPhone(customer);
            // В журнал — только имена полей: значения персональные.
            if (customer.fullName() != null && !customer.fullName().equals(link.getCustomerName())) {
                changes.add("customerName");
                link.setCustomerName(customer.fullName());
            }
            if (customer.email() != null && !customer.email().equals(link.getCustomerEmail())) {
                changes.add("customerEmail");
                link.setCustomerEmail(customer.email());
            }
            if (phone != null && !phone.equals(link.getCustomerPhone())) {
                changes.add("customerPhone");
                link.setCustomerPhone(phone);
            }
        }
        if (request.expiresAt() != null) {
            // Предел срока — от создания ссылки: иначе её продлевали бы бесконечно.
            Instant expiresAt = validateExpiresAt(request.expiresAt(), link.getCreatedAt());
            if (!expiresAt.equals(link.getExpiresAt())) {
                changes.add("expiresAt " + link.getExpiresAt() + " -> " + expiresAt);
                link.setExpiresAt(expiresAt);
            }
        }
        if (request.maxPayments() != null) {
            if (link.getUsageType() != UsageType.MULTIPLE) {
                log.warn("Cannot set maxPayments on SINGLE use link {}", id);
                throw new BusinessException("maxPayments can only be set when usageType is MULTIPLE");
            }
            // Лимит не ниже занятых мест: возвращённые платежи и холды тоже их занимают.
            long occupiedSlots = transactionRepository.countByLinkIdAndStatusIn(id, TransactionStatus.SLOT_OCCUPYING_STATUSES);
            if (request.maxPayments() < occupiedSlots) {
                log.warn("Refusing to lower maxPayments of link {} to {}: {} slots are taken",
                        id, request.maxPayments(), occupiedSlots);
                throw new BusinessException("maxPayments cannot be lowered to " + request.maxPayments()
                        + ": " + occupiedSlots + " slots are taken by payments and holds awaiting capture"
                        + " (a refunded payment still counts as a use)");
            }
            if (!request.maxPayments().equals(link.getMaxPayments())) {
                changes.add("maxPayments " + link.getMaxPayments() + " -> " + request.maxPayments());
                link.setMaxPayments(request.maxPayments());
            }
        }
        if (request.metadata() != null && !request.metadata().equals(link.getMetadata())) {
            changes.add("metadata");
            link.setMetadata(request.metadata());
        }
        // Статус — последним: для ACTIVE нужен срок из этого же запроса.
        if (request.status() != null) {
            applyStatusChange(link, request.status(), changes);
        }

        PaymentLink saved = paymentLinkRepository.save(link);

        // CANCEL — только сама отмена; правка уже отменённой ссылки — UPDATE.
        boolean cancelled = statusBefore != PaymentLinkStatus.CANCELED && saved.getStatus() == PaymentLinkStatus.CANCELED;
        eventPublisher.publishEvent(AuditEvent.of(AuditEntity.PAYMENT_LINK, saved.getId().toString(),
                cancelled ? AuditAction.CANCEL : AuditAction.UPDATE,
                UserPrincipal.getUsername(principal), terminalCompanyId,
                changes.isEmpty() ? "No fields changed" : "Changed " + String.join(", ", changes)));

        log.info("Payment link {} updated: {}", id,
                changes.isEmpty() ? "no fields changed" : String.join(", ", changes));
        return mapper.toResponse(saved, (int) usedCount, refundedCount(id), lastPaidAt(id));
    }

    // Тот же статус — не ошибка: запрос может прислать объект целиком.
    private void applyStatusChange(PaymentLink link, PaymentLinkStatus target, List<String> changes) {
        PaymentLinkStatus current = link.getStatus();
        if (target == current) {
            return;
        }
        // Свой текст отказа: причина в терминале, а не в ссылке.
        if (current == PaymentLinkStatus.SUSPENDED) {
            log.warn("Refusing status change of suspended link {}: {} -> {}", link.getId(), current, target);
            throw new BusinessException("payment link is suspended because its terminal " + link.getTerminalId()
                    + " is blocked; unblock the terminal to bring its links back");
        }
        if (target == PaymentLinkStatus.SUSPENDED) {
            log.warn("Refusing to suspend link {} by hand", link.getId());
            throw new BusinessException("payment link status SUSPENDED is set by blocking terminal "
                    + link.getTerminalId() + ", not on the link itself");
        }
        if (!ALLOWED_STATUS_TRANSITIONS.getOrDefault(current, Collections.emptySet()).contains(target)) {
            log.warn("Refusing status change of link {}: {} -> {}", link.getId(), current, target);
            throw new BusinessException("payment link status cannot be changed from " + current
                    + " to " + target);
        }
        // Просроченную ссылку в ACTIVE не возвращать: оплатить её всё равно нельзя.
        if (target == PaymentLinkStatus.ACTIVE
                && link.getExpiresAt() != null && !link.getExpiresAt().isAfter(Instant.now())) {
            log.warn("Refusing to reactivate link {}: it expired at {}", link.getId(), link.getExpiresAt());
            throw new BusinessException("payment link expired at " + link.getExpiresAt()
                    + " and cannot be reactivated; send a new expiresAt in the same request");
        }
        changes.add("status " + current + " -> " + target);
        link.setStatus(target);
    }

    // У многоразовой ссылки клиента нет: платят разные люди. Отказ, чтобы отправитель знал, что данные не сохранены.
    private static void requireCustomerAllowed(UsageType usageType, CustomerDto customer) {
        if (usageType == UsageType.MULTIPLE && customer != null
                && (hasText(customer.fullName()) || hasText(customer.email()) || hasText(customer.phone()))) {
            throw new BusinessException("customer can only be set on a single-use link");
        }
    }

    // Хранится как +994XXXXXXXXX: провайдеру код страны и номер уходят раздельно.
    private static String normalizedPhone(CustomerDto customer) {
        if (customer == null || !hasText(customer.phone())) {
            return null;
        }
        return CustomerPhone.normalize(customer.phone())
                .orElseThrow(() -> new BusinessException("customer.phone must be an Azerbaijani number: +994 and 9 digits"));
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    // Неверный срок — отказ, а не обрезка: ссылка не должна закрыться, когда мерчант этого не просил.
    private Instant validateExpiresAt(Instant expiresAt, Instant createdAt) {
        if (!expiresAt.isAfter(Instant.now())) {
            log.warn("Refusing expiresAt {}: it is not in the future", expiresAt);
            throw new BusinessException("expiresAt must be in the future");
        }
        // createdAt пуст только у испорченной строки: вернём 400 вместо NPE.
        Instant ceiling = (createdAt != null ? createdAt : Instant.now()).plus(maxLinkTtl);
        if (expiresAt.isAfter(ceiling)) {
            log.warn("Refusing expiresAt {}: the ceiling for this link is {} ({} from its creation time)",
                    expiresAt, ceiling, maxLinkTtl);
            throw new BusinessException("expiresAt must not be later than " + ceiling
                    + ": a payment link may live at most " + formatTtl(maxLinkTtl) + " from the moment it was created");
        }
        return expiresAt;
    }

    // Duration.toString() показал бы мерчанту PT2160H.
    private static String formatTtl(Duration ttl) {
        if (ttl.toDays() > 0 && ttl.minusDays(ttl.toDays()).isZero()) {
            return ttl.toDays() + (ttl.toDays() == 1 ? " day" : " days");
        }
        if (ttl.toHours() > 0 && ttl.minusHours(ttl.toHours()).isZero()) {
            return ttl.toHours() + (ttl.toHours() == 1 ? " hour" : " hours");
        }
        return ttl.toString();
    }

    @Transactional(readOnly = true)
    public PaymentLinkResponse get(UUID id, UserPrincipal principal) {

        log.debug("Request to fetch payment link {}", id);
        PaymentLink link = findLinkOrThrow(id);

        validateAccess(link.getTerminalId(), principal, READ_ROLES);

        return mapper.toResponse(link, (int) usedCount(id), refundedCount(id), lastPaidAt(id));
    }

    @Transactional(readOnly = true)
    public PagedResponse<PaymentLinkSummaryResponse> list(Integer terminal, PaymentLinkStatus status, Pageable pageable, UserPrincipal principal) {
        String userId = UserPrincipal.getUserId(principal);
        Role userRole = UserPrincipal.getRole(principal);
        String rawRole = UserPrincipal.getRawRole(principal);
        String companyId = UserPrincipal.getCompanyId(principal);

        log.debug("Request to list payment links: terminal={}, status={}", terminal, status);
        if (userRole == null || !READ_ROLES.contains(userRole)) {
            log.warn("Access denied. Role {} is not authorized to list payment links.", rawRole);
            throw new InvalidStateException("Access denied: role " + rawRole + " is not authorized for this action");
        }

        boolean globalReader = isGlobalReader(userRole);
        List<Integer> allowedTerminals = Collections.emptyList();

        if (!globalReader) {
            if (companyId == null || companyId.isBlank()) {
                log.warn("Missing companyId claim for non-admin user: {}", userId);
                Page<PaymentLink> emptyPage = new PageImpl<>(Collections.emptyList(), pageable, 0);
                return PagedResponse.of(emptyPage, Collections.emptyList());
            }
            // Сотруднику — только назначенные терминалы.
            allowedTerminals = terminalScope.companyTerminalIds(principal);

            log.debug("Found allowed terminals for company {}: {}", companyId, allowedTerminals);
            if (allowedTerminals.isEmpty()) {
                Page<PaymentLink> emptyPage = new PageImpl<>(Collections.emptyList(), pageable, 0);
                return PagedResponse.of(emptyPage, Collections.emptyList());
            }
        }

        if (terminal != null) {
            validateAccess(terminal, principal, READ_ROLES);
        }

        Page<PaymentLink> page = paymentLinkRepository.search(terminal, allowedTerminals, globalReader, status, pageable);
        Map<UUID, Instant> paidAt = lastPaidAtByLink(page.getContent());
        List<PaymentLinkSummaryResponse> content = page.getContent().stream()
                .map(link -> mapper.toSummary(link, paidAt.get(link.getId())))
                .toList();
        return PagedResponse.of(page, content);
    }

    // Блокировку терминала не проверять: холд остался бы висеть на карте плательщика.
    public PaymentLinkResponse completeDms(UUID transactionId, CompleteDmsRequest request, UserPrincipal principal) {
        log.info("Request to complete DMS: transactionId={}, amount={}", transactionId, request.amount());
        PreparedOperation operation = txTemplate.execute(status -> prepareCapture(transactionId, request, principal));
        MoneyOperationResult capture = callAcquirer(operation,
                () -> acquiringClient.completeDms(operation.providerOrderId(), operation.credentials(), operation.amount()));
        return recordOutcome(operation, () -> recordConfirmedCapture(operation, capture));
    }

    private PreparedOperation prepareCapture(UUID transactionId, CompleteDmsRequest request, UserPrincipal principal) {
        Transaction transaction = lockLinkAndLoadTransaction(transactionId);
        PaymentLink link = transaction.getLink();

        String terminalCompanyId = validateAccess(link.getTerminalId(), principal, MoneyActionRoles.CAPTURE).getCompanyId();
        requireNoOpenAttempt(transactionId);

        // Повторное списание сняло бы деньги дважды.
        if (transaction.getStatus() == TransactionStatus.SUCCESS) {
            log.warn("Refusing repeat capture of transaction {}: it is already SUCCESS", transactionId);
            throw new BusinessException("Transaction has already been captured");
        }
        if (transaction.getStatus() != TransactionStatus.AUTHORIZED
                && transaction.getStatus() != TransactionStatus.PENDING) {
            log.warn("Cannot complete DMS. Transaction {} is in status: {}", transactionId, transaction.getStatus());
            throw new BusinessException("Transaction is in status " + transaction.getStatus() + ". Only PENDING or AUTHORIZED transactions can be completed.");
        }

        if (transaction.getStatus() == TransactionStatus.PENDING) {
            // Холд мог появиться позже: спрашиваем эквайера. PaymentOutcomeUnknownException не ловить: без точного
            // статуса списывать нельзя.
            log.info("Transaction {} is PENDING; polling the acquirer before deciding on the capture", transactionId);
            // Вернутся те же объекты сессии, поэтому link остаётся актуальной.
            transaction = refreshStatus(transaction).transaction();

            if (transaction.getStatus() == TransactionStatus.SUCCESS) {
                log.warn("Refusing capture of transaction {}: the acquirer reports it already settled", transactionId);
                throw new BusinessException("Transaction has already been captured");
            }
            if (transaction.getStatus() != TransactionStatus.AUTHORIZED) {
                // Отказ откатит новый статус, это безопасно: деньги не двигались, строку обновит сверка.
                log.warn("Cannot complete DMS. Transaction {} is still {} at the acquirer", transactionId, transaction.getStatus());
                throw new BusinessException("Transaction is in status " + transaction.getStatus()
                        + " and has not been authorized by the acquirer yet. Capture is only possible for an authorized payment.");
            }
        }

        // Сумму проверить до отправки эквайеру.
        assertCapturableScale(request.amount(), "Capture");
        if (request.amount().compareTo(transaction.getAmount()) > 0) {
            log.warn("Refusing capture of transaction {}: requested {} exceeds the authorized amount {}",
                    transactionId, request.amount(), transaction.getAmount());
            throw new BusinessException("Capture amount exceeds the authorized amount");
        }

        return prepare(transaction, MoneyOperationAttempt.Kind.CAPTURE, request.amount(), null, principal, terminalCompanyId);
    }

    private PaymentLinkResponse recordConfirmedCapture(PreparedOperation operation, MoneyOperationResult capture) {
        Transaction transaction = lockLinkAndLoadTransaction(operation.transactionId(), true);
        PaymentLink link = transaction.getLink();
        // Номера операции от эквайера нужны для спора.
        PaymentLink savedLink = applyCapture(transaction, link, operation.amount(), capture.raw(),
                moneyOperationRecord(capture, operation.amount(), Instant.now()));
        attemptRepository.deleteById(operation.transactionId());
        log.info("Transaction {} captured successfully for {} of the authorized {} and transitioned to SUCCESS.",
                operation.transactionId(), operation.amount(), transaction.getAmount());

        eventPublisher.publishEvent(AuditEvent.of(AuditEntity.TRANSACTION, operation.transactionId().toString(),
                AuditAction.CAPTURE, operation.actor(), operation.terminalCompanyId(),
                "Captured " + operation.amount() + " " + operation.currency() + " of the authorized "
                        + transaction.getAmount() + " (ridByPmo " + capture.ridByPmo()
                        + ", tranActionId " + capture.tranActionId()
                        + ", approvalCode " + capture.approvalCode() + ")"));

        return mapper.toResponse(savedLink, savedLink.getCurrentPaymentsCount(), refundedCount(savedLink.getId()),
                lastPaidAt(savedLink.getId()));
    }

    // amount не менять: это сумма холда, потолок возврата — capturedAmount. Ответ эквайера хранить только через
    // withoutSecrets.
    private PaymentLink applyCapture(Transaction transaction, PaymentLink link, BigDecimal amount,
                                     Map<String, Object> raw, Map<String, Object> evidence) {
        Map<String, Object> mergedResponse = new HashMap<>();
        if (transaction.getProviderResponse() != null) {
            mergedResponse.putAll(transaction.getProviderResponse());
        }
        if (raw != null) {
            mergedResponse.putAll(ProviderPayloads.withoutSecrets(raw));
        }
        mergedResponse.put(CAPTURE_KEY, evidence);
        transaction.setProviderResponse(mergedResponse);
        transaction.setCapturedAmount(amount);
        transaction.setStatus(TransactionStatus.SUCCESS);
        transactionRepository.save(transaction);
        PaymentLinkStatus linkBefore = link.getStatus();

        // Возвращённый платёж тоже занимает место в лимите.
        long usedCount = usedCount(link.getId());
        link.setCurrentPaymentsCount((int) usedCount);
        if (link.getUsageType() == UsageType.SINGLE) {
            log.info("Single-use link {} successfully completed.", link.getId());
            link.setStatus(PaymentLinkStatus.COMPLETED);
        } else if (link.getUsageType() == UsageType.MULTIPLE && link.getMaxPayments() != null && usedCount >= link.getMaxPayments()) {
            log.info("Multi-use link {} reached max payments limit. Transitioned to COMPLETED.", link.getId());
            link.setStatus(PaymentLinkStatus.COMPLETED);
        }
        if (link.getStatus() != linkBefore) {
            statusChanges.link(link.getId(), companyOfTerminal(link.getTerminalId()), linkBefore, link.getStatus(),
                    "payment limit reached by the capture of transaction " + transaction.getId());
        }
        return paymentLinkRepository.save(link);
    }

    // Блокировку терминала не проверять: покупатель не получил бы возврат.
    public RefundResponse refund(UUID transactionId, RefundRequest request, UserPrincipal principal) {
        log.info("Request to refund transaction: transactionId={}, amount={}", transactionId, request.amount());
        PreparedOperation operation = txTemplate.execute(status -> prepareRefund(transactionId, request, principal));
        MoneyOperationResult result = callAcquirer(operation,
                () -> acquiringClient.refund(operation.providerOrderId(), operation.credentials(), operation.amount()));
        return recordOutcome(operation, () -> recordConfirmedRefund(operation, result));
    }

    private PreparedOperation prepareRefund(UUID transactionId, RefundRequest request, UserPrincipal principal) {
        Transaction transaction = lockLinkAndLoadTransaction(transactionId);
        PaymentLink link = transaction.getLink();

        String terminalCompanyId = validateAccess(link.getTerminalId(), principal, MoneyActionRoles.REFUND).getCompanyId();
        requireNoOpenAttempt(transactionId);

        if (transaction.getStatus() != TransactionStatus.SUCCESS && transaction.getStatus() != TransactionStatus.PARTIALLY_REFUNDED) {
            log.warn("Cannot refund transaction. Current status: {}", transaction.getStatus());
            throw new BusinessException("Only successful or partially refunded transactions can be refunded");
        }
        if (capturedAmountUnknown(transaction)) {
            log.warn("Refusing refund of transaction {}: the captured amount of this DMS payment is unknown", transactionId);
            throw new BusinessException("The captured amount of this DMS payment is unknown; check the transaction "
                    + "status to read it from the acquirer before a refund");
        }

        assertCapturableScale(request.amount(), "Refund");

        BigDecimal refundableBase = refundableBase(transaction);
        if (transaction.getRefundedAmount().add(request.amount()).compareTo(refundableBase) > 0) {
            log.warn("Refund amount {} exceeds the remaining captured amount of transaction {} (captured {}, already refunded {}).",
                    request.amount(), transactionId, refundableBase, transaction.getRefundedAmount());
            throw new BusinessException("Refund amount exceeds the captured amount of the transaction");
        }

        return prepare(transaction, MoneyOperationAttempt.Kind.REFUND, request.amount(), reasonOf(request.reason()),
                principal, terminalCompanyId);
    }

    private RefundResponse recordConfirmedRefund(PreparedOperation operation, MoneyOperationResult result) {
        Transaction transaction = lockLinkAndLoadTransaction(operation.transactionId(), true);

        // Номер возврата не выдумывать: в споре это хуже, чем никакого.
        if (result.tranActionId() == null) {
            log.warn("Acquirer confirmed the refund of transaction {} (ridByPmo {}) without a tranActionId; "
                    + "the refund response will carry no refundId", operation.transactionId(), result.ridByPmo());
        }
        // Одно время на обе записи, чтобы статистика и история не расходились.
        Instant refundedAt = Instant.now();
        applyRefund(transaction, operation.amount(), refundedAt, result.ridByPmo(), result.raw(),
                moneyOperationRecord(result, operation.amount(), refundedAt));
        attemptRepository.deleteById(operation.transactionId());

        eventPublisher.publishEvent(AuditEvent.of(AuditEntity.TRANSACTION, operation.transactionId().toString(),
                AuditAction.REFUND, operation.actor(), operation.terminalCompanyId(),
                "Refunded " + operation.amount() + " " + operation.currency() + " of " + refundableBase(transaction)
                        + "; refunded so far " + transaction.getRefundedAmount() + ", transaction now "
                        + transaction.getStatus() + " (ridByPmo " + result.ridByPmo()
                        + ", tranActionId " + result.tranActionId()
                        + ", approvalCode " + result.approvalCode() + ")" + operation.reasonSuffix()));

        return new RefundResponse(
                transaction.getId(),
                transaction.getStatus().name(),
                operation.amount(),
                result.tranActionId(),
                result.ridByPmo(),
                result.approvalCode()
        );
    }

    // Возвраты хранятся списком: частичных бывает несколько.
    private void applyRefund(Transaction transaction, BigDecimal amount, Instant refundedAt, String ridByPmo,
                             Map<String, Object> raw, Map<String, Object> evidence) {
        Map<String, Object> mergedResponse = new HashMap<>();
        if (transaction.getProviderResponse() != null) {
            mergedResponse.putAll(transaction.getProviderResponse());
        }
        if (raw != null) {
            mergedResponse.putAll(ProviderPayloads.withoutSecrets(raw));
        }
        List<Object> refunds = new ArrayList<>();
        if (mergedResponse.get(REFUNDS_KEY) instanceof List<?> previous) {
            refunds.addAll(previous);
        }
        refunds.add(evidence);
        mergedResponse.put(REFUNDS_KEY, refunds);
        transaction.setProviderResponse(mergedResponse);

        BigDecimal refundableBase = refundableBase(transaction);
        BigDecimal newRefundedAmount = transaction.getRefundedAmount().add(amount);
        transaction.setRefundedAmount(newRefundedAmount);
        if (newRefundedAmount.compareTo(refundableBase) == 0) {
            log.info("Transaction {} fully refunded.", transaction.getId());
            transaction.setStatus(TransactionStatus.REFUNDED);
        } else {
            log.info("Transaction {} partially refunded. Total refunded: {}", transaction.getId(), newRefundedAmount);
            transaction.setStatus(TransactionStatus.PARTIALLY_REFUNDED);
        }
        transactionRepository.save(transaction);
        transactionRefundRepository.save(TransactionRefund.builder()
                .transaction(transaction)
                .amount(amount)
                .refundedAt(refundedAt)
                .ridByPmo(ridByPmo)
                .build());
    }

    // Шаги: проверки и строка попытки под замком; вызов эквайера без транзакции; запись итога. Строка без итога не
    // даёт повторить операцию.
    private record PreparedOperation(UUID transactionId, MoneyOperationAttempt.Kind kind, BigDecimal amount,
                                     String providerOrderId, ProviderCredentials credentials, String currency,
                                     String actor, String terminalCompanyId, String reason) {

        String reasonSuffix() {
            return reason == null ? "" : "; reason: " + reason;
        }
    }

    private PreparedOperation prepare(Transaction transaction, MoneyOperationAttempt.Kind kind, BigDecimal amount,
                                      String reason, UserPrincipal principal, String terminalCompanyId) {
        PaymentLink link = transaction.getLink();
        Terminal terminal = terminalRepository.findById(link.getTerminalId())
                .orElseThrow(() -> {
                    log.error("Terminal {} configuration missing for transaction {}", link.getTerminalId(), transaction.getId());
                    return new BusinessException("Terminal configuration not found");
                });
        // Логин и пароль получить до строки попытки: их отсутствие — отказ, а не неизвестный исход.
        ProviderCredentials credentials = providerCredentials.forTerminal(terminal);
        String actor = UserPrincipal.getUsername(principal);
        attemptRepository.save(MoneyOperationAttempt.builder()
                .transactionId(transaction.getId())
                .kind(kind)
                .amount(amount)
                .state(MoneyOperationAttempt.State.IN_PROGRESS)
                .startedBy(actor)
                .startedAt(Instant.now())
                .build());
        log.info("Sending {} of {} to the acquirer for providerOrderId: {}", kind, amount, transaction.getProviderOrderId());
        return new PreparedOperation(transaction.getId(), kind, amount, transaction.getProviderOrderId(), credentials,
                link.getCurrency(), actor, terminalCompanyId, reason);
    }

    private static String reasonOf(String raw) {
        return raw == null || raw.isBlank() ? null : raw.strip();
    }

    // Пока исход прошлой операции не записан, новую не отправлять: деньги могли уже уйти.
    private void requireNoOpenAttempt(UUID transactionId) {
        attemptRepository.findById(transactionId).ifPresent(attempt -> {
            boolean unknown = attempt.outcomeUnknown(Instant.now());
            log.warn("Refusing a money operation on transaction {}: an earlier {} of {} is {}", transactionId,
                    attempt.getKind(), attempt.getAmount(), unknown ? "of unknown outcome" : "still in progress");
            throw new ConflictException(unknown
                    ? "An earlier " + attempt.getKind().name().toLowerCase() + " of this transaction has an unknown "
                            + "outcome; a system administrator must resolve it before another money operation"
                    : "Another money operation on this transaction is in progress");
        });
    }

    // Нет подтверждения эквайера — 502, а не успех.
    private MoneyOperationResult callAcquirer(PreparedOperation operation, Supplier<MoneyOperationResult> call) {
        try {
            return call.get();
        } catch (PaymentOutcomeUnknownException e) {
            markAttemptUnknown(operation.transactionId());
            auditLogService.logUnresolved(AuditEntity.TRANSACTION, operation.transactionId().toString(),
                    auditActionOf(operation.kind()), operation.actor(), operation.terminalCompanyId(),
                    capitalized(operation.kind()) + " of " + operation.amount() + " " + operation.currency()
                            + " left unconfirmed by the acquirer (providerOrderId " + operation.providerOrderId()
                            + "): " + e.getMessage() + ". Outcome unknown — a system administrator must reconcile "
                            + "it with the provider and resolve it before another money operation." + operation.reasonSuffix());
            throw e;
        } catch (RuntimeException e) {
            // Деньги не двигались: снимаем запрет на повтор.
            releaseAttempt(operation.transactionId());
            // Отказ эквайера пишем в журнал. Разомкнутый breaker ничего не отправлял, записи нет.
            if (e instanceof BusinessException) {
                auditLogService.logDeclined(AuditEntity.TRANSACTION, operation.transactionId().toString(),
                        auditActionOf(operation.kind()), operation.actor(), operation.terminalCompanyId(),
                        capitalized(operation.kind()) + " of " + operation.amount() + " " + operation.currency()
                                + " declined by the acquirer (providerOrderId " + operation.providerOrderId() + "): "
                                + e.getMessage() + operation.reasonSuffix());
            }
            throw e;
        }
    }

    // Деньги ушли, а записать не вышло: исход неизвестен, а не 500. Строка попытки остаётся и не даёт повторить.
    private <T> T recordOutcome(PreparedOperation operation, Supplier<T> record) {
        try {
            return txTemplate.execute(status -> record.get());
        } catch (RuntimeException e) {
            // Без стектрейса: его напечатает GlobalExceptionHandler.
            log.error("The acquirer confirmed the {} of {} on transaction {}, but recording it failed: {}",
                    operation.kind(), operation.amount(), operation.transactionId(), e.getMessage());
            markAttemptUnknown(operation.transactionId());
            throw new PaymentOutcomeUnknownException("The acquirer confirmed the " + operation.kind().name().toLowerCase()
                    + ", but the portal failed to record it; a system administrator must resolve the outcome", e);
        }
    }

    private void markAttemptUnknown(UUID transactionId) {
        try {
            txTemplate.executeWithoutResult(status -> attemptRepository.findById(transactionId).ifPresent(attempt -> {
                attempt.setState(MoneyOperationAttempt.State.UNKNOWN);
                attemptRepository.save(attempt);
            }));
        } catch (RuntimeException e) {
            // Не страшно: через STALE_AFTER исход и так будет считаться неизвестным.
            log.error("Could not mark the money operation on transaction {} as of unknown outcome", transactionId, e);
        }
    }

    private void releaseAttempt(UUID transactionId) {
        try {
            txTemplate.executeWithoutResult(status -> attemptRepository.deleteById(transactionId));
        } catch (RuntimeException e) {
            log.error("Could not release the money operation on transaction {}; it will read as of unknown outcome "
                    + "after {} and need resolving", transactionId, MoneyOperationAttempt.STALE_AFTER, e);
        }
    }

    // Администратор сверил операцию с провайдером: прошла — записываем, нет — снимаем запрет на повтор. Ещё идущую не
    // трогать.
    @Transactional
    public TransactionResponse resolveOutcome(UUID transactionId, boolean executed, UserPrincipal principal) {
        Transaction transaction = lockLinkAndLoadTransaction(transactionId);
        PaymentLink link = transaction.getLink();
        String terminalCompanyId = validateAccess(link.getTerminalId(), principal, MoneyActionRoles.RESOLVE).getCompanyId();
        MoneyOperationAttempt attempt = attemptRepository.findById(transactionId)
                .orElseThrow(() -> new ConflictException("This transaction has no money operation awaiting resolution"));
        Instant now = Instant.now();
        if (!attempt.outcomeUnknown(now)) {
            throw new ConflictException("The money operation on this transaction is still in progress");
        }
        String admin = UserPrincipal.getUsername(principal);
        if (executed) {
            Map<String, Object> evidence = new HashMap<>();
            evidence.put("amount", attempt.getAmount().setScale(2, RoundingMode.UNNECESSARY).toPlainString());
            evidence.put("at", attempt.getStartedAt().toString());
            evidence.put("resolvedBy", admin);
            evidence.put("resolvedAt", now.toString());
            if (attempt.getKind() == MoneyOperationAttempt.Kind.CAPTURE) {
                applyCapture(transaction, link, attempt.getAmount(), null, evidence);
            } else {
                if (transaction.getRefundedAmount().add(attempt.getAmount()).compareTo(refundableBase(transaction)) > 0) {
                    throw new ConflictException("Recording this refund would exceed the captured amount of the transaction");
                }
                applyRefund(transaction, attempt.getAmount(), attempt.getStartedAt(), null, null, evidence);
            }
        }
        attemptRepository.delete(attempt);
        log.info("Unknown {} of {} on transaction {} resolved by {} as {}", attempt.getKind(), attempt.getAmount(),
                transactionId, admin, executed ? "executed" : "not executed");
        eventPublisher.publishEvent(AuditEvent.of(AuditEntity.TRANSACTION, transactionId.toString(),
                AuditAction.RESOLVE, admin, terminalCompanyId,
                "Unknown " + attempt.getKind().name().toLowerCase() + " of " + attempt.getAmount() + " "
                        + link.getCurrency() + " started by " + attempt.getStartedBy() + " at " + attempt.getStartedAt()
                        + " resolved as " + (executed ? "executed: recorded without acquirer references"
                        : "not executed: nothing recorded")));
        return mapToTransactionResponse(transaction, actionsOf(transaction, principal));
    }

    private static String auditActionOf(MoneyOperationAttempt.Kind kind) {
        return kind == MoneyOperationAttempt.Kind.CAPTURE ? AuditAction.CAPTURE : AuditAction.REFUND;
    }

    private static String capitalized(MoneyOperationAttempt.Kind kind) {
        return kind == MoneyOperationAttempt.Kind.CAPTURE ? "Capture" : "Refund";
    }

    // Сначала замок ссылки, потом чтение транзакции: иначе два возврата или списания пройдут сразу. Другой порядок
    // грозит взаимной блокировкой.
    private Transaction lockLinkAndLoadTransaction(UUID transactionId) {
        return lockLinkAndLoadTransaction(transactionId, false);
    }

    private Transaction lockLinkAndLoadTransaction(UUID transactionId, boolean waitForLock) {
        UUID linkId = transactionRepository.findLinkIdById(transactionId)
                .orElseThrow(() -> {
                    log.warn("Transaction not found for a money operation: {}", transactionId);
                    return new ResourceNotFoundException("Transaction not found: " + transactionId);
                });
        (waitForLock ? paymentLinkRepository.findWithWaitingLockById(linkId) : paymentLinkRepository.findWithLockById(linkId))
                .orElseThrow(() -> new ResourceNotFoundException("Payment link not found: " + linkId));
        return transactionRepository.findById(transactionId)
                .orElseThrow(() -> new ResourceNotFoundException("Transaction not found: " + transactionId));
    }

    // Сумма — в том виде, в каком ушла эквайеру; лишние знаки отсечены раньше.
    private static Map<String, Object> moneyOperationRecord(MoneyOperationResult result, BigDecimal amount, Instant at) {
        Map<String, Object> evidence = new HashMap<>();
        evidence.put("tranActionId", result.tranActionId());
        evidence.put("ridByPmo", result.ridByPmo());
        evidence.put("approvalCode", result.approvalCode());
        evidence.put("amount", amount.setScale(2, RoundingMode.UNNECESSARY).toPlainString());
        evidence.put("at", at.toString());
        return evidence;
    }

    // Вернуть можно не больше списанного: у DMS списать могли меньше суммы холда.
    private static BigDecimal refundableBase(Transaction tx) {
        return tx.getCapturedAmount() != null ? tx.getCapturedAmount() : tx.getAmount();
    }

    // Списанная сумма неизвестна — возврат закрыт, иначе вернут лишнее. То же правило — в MoneyActions.
    private static boolean capturedAmountUnknown(Transaction tx) {
        return tx.getLink() != null && tx.getLink().getPaymentType() == PaymentType.DMS
                && tx.getCapturedAmount() == null && TransactionStatus.PAID_STATUSES.contains(tx.getStatus());
    }

    // Списано больше холда — считаем сумму неизвестной.
    private static Optional<BigDecimal> capturedAmountOf(Transaction tx, Map<String, Object> orderDetails) {
        Optional<BigDecimal> captured = ProviderOrderDetails.capturedAmount(orderDetails)
                .filter(amount -> amount.compareTo(tx.getAmount()) <= 0);
        if (captured.isPresent()) {
            log.info("Transaction {} (providerOrderId {}): the acquirer's order history shows {} captured of the "
                    + "authorized {}", tx.getId(), tx.getProviderOrderId(), captured.get(), tx.getAmount());
        } else {
            log.warn("Transaction {} (providerOrderId {}): the captured amount of this DMS payment cannot be read from "
                    + "the acquirer's order history; refunds stay closed until a status check reads it",
                    tx.getId(), tx.getProviderOrderId());
        }
        return captured;
    }

    // Третий знак — отказ здесь: клиент сумму не округляет и бросил бы исключение.
    private static void assertCapturableScale(BigDecimal amount, String operation) {
        if (amount.scale() > 2) {
            log.warn("Refusing {} of {}: more than two decimal places", operation.toLowerCase(), amount);
            throw new BusinessException(operation + " amount must not have more than two decimal places");
        }
    }

    // Опрос — под замком ссылки: иначе старые данные затрут только что подтверждённое списание.
    @Transactional
    public TransactionResponse checkAndStatusUpdate(String identifier, UserPrincipal principal) {

        log.info("Request to check transaction status: identifier={}", identifier);

        UUID transactionId = resolveTransactionId(identifier);
        Integer terminalId = transactionRepository.findTerminalIdById(transactionId)
                .orElseThrow(() -> new ResourceNotFoundException("Transaction not found: " + identifier));
        requireStatusReadable(identifier, terminalId, principal);
        Transaction tx = lockLinkAndLoadTransaction(transactionId);
        Transaction refreshed = tx.getStatus() == TransactionStatus.SUCCESS && capturedAmountUnknown(tx)
                ? recoverCapturedAmount(tx)
                : refreshStatus(tx).transaction();
        return mapToTransactionResponse(refreshed, actionsOf(refreshed, principal));
    }

    // Только дописать сумму, статус не трогать: эквайер и после списания может ответить Authorized, и оплата стала бы
    // холдом.
    private Transaction recoverCapturedAmount(Transaction tx) {
        Map<String, Object> orderDetails = acquiringClient.getOrderStatus(tx.getProviderOrderId(), tx.getProviderPassword(),
                providerCredentials.forTerminal(statusCheckTerminal(tx)));
        Object raw = orderDetails != null ? orderDetails.get("status") : null;
        ProviderOrderOutcome outcome = ProviderOrderStatus.classify(raw);
        if (outcome != ProviderOrderOutcome.PAID) {
            log.warn("The captured amount of transaction {} stays unknown: the acquirer reports \"{}\" for a settled "
                    + "DMS payment", tx.getId(), raw);
            return tx;
        }
        Optional<BigDecimal> captured = capturedAmountOf(tx, orderDetails);
        if (captured.isEmpty()) {
            return tx;
        }
        Map<String, Object> stored = new HashMap<>(ProviderPayloads.withoutSecrets(orderDetails));
        stored.put(STATUS_OUTCOME_KEY, outcome.name());
        tx.setProviderResponse(stored);
        tx.setCapturedAmount(captured.get());
        return transactionRepository.save(tx);
    }

    private Terminal statusCheckTerminal(Transaction tx) {
        Integer terminalId = tx.getLink().getTerminalId();
        return terminalRepository.findById(terminalId)
                .orElseThrow(() -> {
                    log.error("Terminal {} configuration missing for transaction status check {}", terminalId, tx.getId());
                    return new BusinessException("Terminal configuration not found");
                });
    }

    // Чужой заказ — 404, как несуществующий: иначе номера найдут перебором. В журнал — без компании, чтобы перебор не
    // шёл через него.
    private void requireStatusReadable(String identifier, Integer terminalId, UserPrincipal principal) {
        Role role = UserPrincipal.getRole(principal);
        if (role == null || !READ_ROLES.contains(role) || isGlobalReader(role)) {
            validateAccess(terminalId, principal, READ_ROLES);
            return;
        }
        String companyId = UserPrincipal.getCompanyId(principal);
        Terminal terminal = terminalRepository.findById(terminalId).orElse(null);
        boolean ownTerminal = companyId != null && terminal != null && companyId.equals(terminal.getCompanyId());
        if (!ownTerminal) {
            log.warn("Status of transaction {} refused to company {}: terminal {} belongs to another company; "
                    + "answered as not found", identifier, companyId, terminalId);
            auditLogService.logDenied(AuditEntity.TERMINAL, String.valueOf(terminalId), AuditAction.READ,
                    UserPrincipal.getUsername(principal), null,
                    "Denied: role " + role + " of company " + companyId + " asked for the status of transaction "
                            + identifier + " on terminal " + terminalId + " of another company");
            throw new ResourceNotFoundException("Transaction not found: " + identifier);
        }
        // Тоже 404, но отказ с компанией: руководитель должен его видеть.
        if (!terminalScope.allows(principal, terminal)) {
            log.warn("Status of transaction {} refused: terminal {} is not assigned to the employee; answered as "
                    + "not found", identifier, terminalId);
            auditLogService.logDenied(AuditEntity.TERMINAL, String.valueOf(terminalId), AuditAction.READ,
                    UserPrincipal.getUsername(principal), companyId,
                    "Denied: employee of company " + companyId + " asked for the status of transaction "
                            + identifier + " on terminal " + terminalId + " not assigned to it");
            throw new ResourceNotFoundException("Transaction not found: " + identifier);
        }
    }

    // Страница публичная, ключ случайный. Сбой опроса её не ломает: покажем последнее состояние. Пусто — не выдаём,
    // есть ли операция.
    public Optional<PaymentReceiptView> refreshByRidByMerchant(UUID ridByMerchant) {
        Optional<UUID> found = transactionRepository.findIdByRidByMerchant(ridByMerchant);
        if (found.isEmpty()) {
            log.info("No transaction matches the ridByMerchant on the return page request");
            return Optional.empty();
        }

        UUID transactionId = found.get();
        try {
            return Optional.of(txTemplate.execute(status ->
                    paymentReceipts.of(refreshStatus(lockLinkAndLoadTransaction(transactionId)).transaction())));
        } catch (OptimisticLockingFailureException e) {
            // Повтор делает контроллер.
            throw e;
        } catch (PessimisticLockingFailureException e) {
            log.info("Transaction {} is being changed by another request; the return page shows the last known state",
                    transactionId);
        } catch (RuntimeException e) {
            log.warn("Status refresh failed for transaction {}: {}; rendering the last known state", transactionId, e.getMessage());
        }
        return txTemplate.execute(status -> transactionRepository.findById(transactionId).map(paymentReceipts::of));
    }

    // Платёж закрыл портал, а не эквайер.
    static final String RECONCILIATION_OUTCOME_KEY = "reconciliationOutcome";

    // Плательщик так и не вернулся.
    static final String OUTCOME_ABANDONED_TIMEOUT = "ABANDONED_TIMEOUT";

    // Как портал понял статус эквайера.
    static final String STATUS_OUTCOME_KEY = "mpStatusOutcome";

    // Статус эквайера дословно, для ручного разбора.
    static final String PROVIDER_STATUS_KEY = "mpProviderStatus";

    // Данные подтверждённого списания.
    static final String CAPTURE_KEY = "mpCapture";

    // Подтверждённые возвраты, формат как у CAPTURE_KEY.
    static final String REFUNDS_KEY = "mpRefunds";

    static final String DECLINE_REASON_KEY = "mpDeclineReason";

    // По outcome решаем, можно ли закрыть платёж по таймауту.
    public record StatusRefresh(Transaction transaction, ProviderOrderOutcome outcome) {}

    // Своя транзакция: сбой одной строки не откатит остальные. FAILED — только если эквайер ответил NON_FINAL и срок
    // вышел. Занятая ссылка ждёт следующего прохода.
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void reconcileOne(UUID transactionId, Duration maxAge) {
        if (transactionRepository.findLinkIdById(transactionId).isEmpty()) {
            log.debug("Reconciliation skipped: transaction {} no longer exists", transactionId);
            return;
        }
        Transaction tx = lockLinkAndLoadTransaction(transactionId);
        if (tx.getStatus() != TransactionStatus.PENDING) {
            log.debug("Reconciliation skipped: transaction {} is already {}", transactionId, tx.getStatus());
            return;
        }

        StatusRefresh refresh;
        try {
            refresh = refreshStatus(tx);
        } catch (RuntimeException e) {
            // Эквайер не ответил или отказал: остаётся PENDING до следующего прохода.
            log.warn("Reconciliation could not reach the acquirer for transaction {}: {}. Leaving it PENDING.",
                    transactionId, e.getMessage());
            return;
        }
        tx = refresh.transaction();

        if (tx.getStatus() != TransactionStatus.PENDING) {
            log.info("Reconciliation settled transaction {} as {}", transactionId, tx.getStatus());
            return;
        }

        // По таймауту закрывать только NON_FINAL, остальное разбирает человек.
        ProviderOrderOutcome outcome = refresh.outcome();
        if (outcome == ProviderOrderOutcome.UNKNOWN || outcome == ProviderOrderOutcome.SETTLED_OTHER) {
            log.debug("Reconciliation leaves transaction {} PENDING: outcome {} is never timed out", transactionId, outcome);
            return;
        }
        if (outcome != ProviderOrderOutcome.NON_FINAL) {
            // Защита: новый outcome не должен молча получить право на закрытие по таймауту.
            log.warn("Reconciliation is leaving transaction {} PENDING: outcome {} is not eligible for the "
                    + "abandonment timeout", transactionId, outcome);
            return;
        }

        Instant createdAt = tx.getCreatedAt();
        if (createdAt == null || createdAt.isAfter(Instant.now().minus(maxAge))) {
            log.debug("Transaction {} is still PENDING but younger than {}; giving the payer more time",
                    transactionId, maxAge);
            return;
        }

        Map<String, Object> mergedResponse = new HashMap<>();
        if (tx.getProviderResponse() != null) {
            mergedResponse.putAll(tx.getProviderResponse());
        }
        // Отличает наш таймаут от отказа эквайера.
        mergedResponse.put(RECONCILIATION_OUTCOME_KEY, OUTCOME_ABANDONED_TIMEOUT);
        mergedResponse.put("reconciledAt", Instant.now().toString());
        tx.setProviderResponse(mergedResponse);
        tx.setStatus(TransactionStatus.FAILED);
        transactionRepository.save(tx);
        statusChanges.transaction(tx.getId(), companyOfTerminal(tx.getLink().getTerminalId()), TransactionStatus.PENDING,
                TransactionStatus.FAILED, "abandoned by the payer: the acquirer order is still non-final after " + maxAge);

        // Ссылку не трогать: её можно оплатить новой попыткой.
        log.info("Transaction {} abandoned by the payer (older than {}, acquirer still non-final); marked FAILED",
                transactionId, maxAge);
    }

    // Только номер: саму транзакцию читать после замка ссылки, иначе данные устареют.
    private UUID resolveTransactionId(String identifier) {
        try {
            UUID uuid = UUID.fromString(identifier);
            if (transactionRepository.existsById(uuid)) {
                return uuid;
            }
        } catch (IllegalArgumentException ignored) {}

        return transactionRepository.findIdByProviderOrderId(identifier)
                .orElseThrow(() -> {
                    log.warn("Transaction not found for identifier: {}", identifier);
                    return new ResourceNotFoundException("Transaction not found: " + identifier);
                });
    }

    // Блокировку терминала не проверять: начатые платежи навсегда застряли бы в PENDING.
    StatusRefresh refreshStatus(Transaction tx) {
        if (tx.getStatus() == TransactionStatus.SUCCESS || tx.getStatus() == TransactionStatus.FAILED
                || tx.getStatus() == TransactionStatus.REFUNDED || tx.getStatus() == TransactionStatus.PARTIALLY_REFUNDED) {
            log.debug("Transaction {} already in terminal state: {}", tx.getId(), tx.getStatus());
            return new StatusRefresh(tx, ProviderOrderOutcome.UNKNOWN);
        }

        UUID transactionId = tx.getId();
        TransactionStatus before = tx.getStatus();
        PaymentLink link = tx.getLink();
        Terminal terminal = statusCheckTerminal(tx);

        Map<String, Object> orderDetails = acquiringClient.getOrderStatus(tx.getProviderOrderId(), tx.getProviderPassword(),
                providerCredentials.forTerminal(terminal));
        if (orderDetails == null) {
            log.warn("Acquirer returned no order payload for transaction {} (providerOrderId {}); "
                    + "treating the status as unknown", transactionId, tx.getProviderOrderId());
        }
        // К String не приводить: неожиданный тип уронил бы денежную операцию.
        Object raw = orderDetails != null ? orderDetails.get("status") : null;
        ProviderOrderOutcome outcome = ProviderOrderStatus.classify(raw);
        log.debug("Provider order status check result: transactionId={}, providerStatus=\"{}\", outcome={}",
                transactionId, raw, outcome);

        boolean holdReleased = false;
        PaymentLinkStatus linkBefore = link.getStatus();
        switch (outcome) {
            case PAID -> {
                tx.setStatus(TransactionStatus.SUCCESS);
                if (link.getPaymentType() == PaymentType.DMS && tx.getCapturedAmount() == null) {
                    // Списали мимо портала или до первого опроса: сумму берём из истории заказа.
                    capturedAmountOf(tx, orderDetails).ifPresent(tx::setCapturedAmount);
                }
                // «+ 1» не добавлять: Hibernate уже записал эту транзакцию в базу, она посчиталась бы дважды.
                long usedCount = usedCount(link.getId());
                link.setCurrentPaymentsCount((int) usedCount);
                if (link.getUsageType() == UsageType.SINGLE) {
                    log.info("Single-use link {} completed due to status transition to SUCCESS.", link.getId());
                    link.setStatus(PaymentLinkStatus.COMPLETED);
                } else if (link.getUsageType() == UsageType.MULTIPLE && link.getMaxPayments() != null && usedCount >= link.getMaxPayments()) {
                    log.info("Multi-use link {} completed due to status transition to SUCCESS and limit reached.", link.getId());
                    link.setStatus(PaymentLinkStatus.COMPLETED);
                }
                paymentLinkRepository.save(link);
            }
            case AUTHORIZED -> tx.setStatus(TransactionStatus.AUTHORIZED);
            case FAILED_FINAL -> tx.setStatus(TransactionStatus.FAILED);
            case NON_FINAL -> {
                // Ещё не оплачено: по таймауту закроет reconcileOne.
            }
            case SETTLED_OTHER -> {
                if ((tx.getStatus() == TransactionStatus.AUTHORIZED || tx.getStatus() == TransactionStatus.PENDING)
                        && ProviderOrderDetails.isReleasedAuthorization(orderDetails)) {
                    // Банк снял холд без списания: денег нет, место в лимите свободно.
                    log.info("Acquirer released the authorization of transaction {} (providerOrderId {}) "
                            + "without a capture; marking it FAILED", transactionId, tx.getProviderOrderId());
                    tx.setStatus(TransactionStatus.FAILED);
                    holdReleased = true;
                } else {
                    // Отменили, вернули или закрыли мимо портала. Сумм не знаем: статус не менять, разбирать вручную.
                    if (firstNotice(transactionId, raw)) {
                        log.warn("Transaction {} (provider order {}) stays {}: the acquirer reports \"{}\", set outside "
                                + "this service — never timed out, review the money by hand",
                                transactionId, tx.getProviderOrderId(), tx.getStatus(), raw);
                    }
                }
            }
            case UNKNOWN -> {
                if (firstNotice(transactionId, raw)) {
                    log.warn("Transaction {} (provider order {}) stays {}: unknown acquirer status \"{}\" — never timed "
                            + "out; if legitimate, add it to ProviderOrderStatus",
                            transactionId, tx.getProviderOrderId(), tx.getStatus(), raw);
                }
            }
        }
        if (outcome != ProviderOrderOutcome.UNKNOWN && outcome != ProviderOrderOutcome.SETTLED_OTHER) {
            noticedProviderStatuses.remove(transactionId);
        }

        // Копия: ответ бывает неизменяемым. В нём есть пароль заказа, сохранять только через withoutSecrets.
        Map<String, Object> stored = new HashMap<>();
        if (orderDetails != null) {
            // Новый ответ заменяет прежний вместе со старой меткой статуса.
            stored.putAll(ProviderPayloads.withoutSecrets(orderDetails));
        } else if (tx.getProviderResponse() != null) {
            // Ответа нет — храним прежний. withoutSecrets нужен и здесь: в старых строках может быть пароль.
            stored.putAll(ProviderPayloads.withoutSecrets(tx.getProviderResponse()));
        }
        stored.put(STATUS_OUTCOME_KEY, outcome.name());
        if ((outcome == ProviderOrderOutcome.UNKNOWN || outcome == ProviderOrderOutcome.SETTLED_OTHER) && raw != null) {
            stored.put(PROVIDER_STATUS_KEY, String.valueOf(raw));
        }
        if (outcome == ProviderOrderOutcome.FAILED_FINAL) {
            // Мерчант увидит причину отказа, а не просто FAILED.
            ProviderDeclineReason.extract(orderDetails).ifPresent(reason -> {
                log.info("Acquirer decline reason for transaction {}: \"{}\"", transactionId, reason);
                stored.put(DECLINE_REASON_KEY, reason);
            });
        }
        if (holdReleased) {
            stored.put(DECLINE_REASON_KEY, "Authorization released by the acquirer without capture");
        }
        // Отметку не снимать: в этом ответе данных о карте может не быть.
        if (ProviderOrderDetails.hasCardOperation(orderDetails)) {
            tx.setCardSubmitted(true);
        }
        tx.setProviderResponse(stored);
        tx = transactionRepository.save(tx);
        // Без смены статуса не пишем: сверка опрашивает сотни раз в день.
        if (tx.getStatus() != before) {
            log.info("Transaction {} is now {} (was {}), acquirer status \"{}\"", tx.getId(), tx.getStatus(), before, raw);
            statusChanges.transaction(tx.getId(), terminal.getCompanyId(), before, tx.getStatus(),
                    (holdReleased ? "authorization released by the acquirer without capture"
                            : "acquirer reports \"" + raw + "\"") + " (providerOrderId " + tx.getProviderOrderId() + ")");
            if (link.getStatus() != linkBefore) {
                statusChanges.link(link.getId(), terminal.getCompanyId(), linkBefore, link.getStatus(),
                        "payment limit reached by transaction " + tx.getId());
            }
        } else {
            log.debug("Transaction {} stays {}, acquirer status \"{}\"", tx.getId(), tx.getStatus(), raw);
        }

        return new StatusRefresh(tx, outcome);
    }

    // Терминала нет — запись журнала без компании.
    private String companyOfTerminal(Integer terminalId) {
        return terminalRepository.findById(terminalId).map(Terminal::getCompanyId).orElse(null);
    }

    // Потолок, чтобы память не росла бесконечно.
    private boolean firstNotice(UUID transactionId, Object raw) {
        if (noticedProviderStatuses.size() >= NOTICED_STATUSES_CEILING) {
            noticedProviderStatuses.clear();
        }
        return !String.valueOf(raw).equals(noticedProviderStatuses.put(transactionId, String.valueOf(raw)));
    }

    @Transactional(readOnly = true)
    public PagedResponse<TransactionResponse> listTransactions(Pageable pageable, UserPrincipal principal) {
        String userId = UserPrincipal.getUserId(principal);
        Role userRole = UserPrincipal.getRole(principal);
        String rawRole = UserPrincipal.getRawRole(principal);
        String companyId = UserPrincipal.getCompanyId(principal);

        log.debug("Request to list transactions");
        if (userRole == null || !READ_ROLES.contains(userRole)) {
            log.warn("Access denied. Role {} is not authorized to list transactions.", rawRole);
            throw new InvalidStateException("Access denied: role " + rawRole + " is not authorized for this action");
        }

        Page<Transaction> page;
        if (isGlobalReader(userRole)) {
            page = transactionRepository.findAllBy(pageable);
        } else {
            if (companyId == null || companyId.isBlank()) {
                log.warn("Missing companyId claim for non-admin user: {}", userId);
                return PagedResponse.of(new PageImpl<>(Collections.emptyList(), pageable, 0), Collections.emptyList());
            }
            // Сотруднику — только назначенные терминалы.
            List<Integer> allowedTerminals = terminalScope.companyTerminalIds(principal);

            log.debug("Found allowed terminals for company {}: {}", companyId, allowedTerminals);
            if (allowedTerminals.isEmpty()) {
                return PagedResponse.of(new PageImpl<>(Collections.emptyList(), pageable, 0), Collections.emptyList());
            }
            page = transactionRepository.findByLink_TerminalIdIn(allowedTerminals, pageable);
        }

        List<TransactionResponse> content = page.getContent().stream()
                .map(this::mapToTransactionResponse)
                .toList();
        return PagedResponse.of(page, content);
    }

    // Доступ к транзакциям ссылки — как к самой ссылке.
    @Transactional(readOnly = true)
    public List<TransactionResponse> getTransactionsByLinkId(UUID linkId, UserPrincipal principal) {
        PaymentLink link = findLinkOrThrow(linkId);
        validateAccess(link.getTerminalId(), principal, READ_ROLES);
        return transactionRepository.findByLinkIdOrderByCreatedAtDesc(linkId).stream()
                .map(this::mapToTransactionResponse)
                .toList();
    }

    // Эквайера не спрашивает: свежий статус — в /{identifier}/status.
    @Transactional(readOnly = true)
    public TransactionResponse getTransaction(UUID id, UserPrincipal principal) {
        Transaction tx = transactionRepository.findById(id)
                .orElseThrow(() -> {
                    log.warn("Transaction not found: {}", id);
                    return new ResourceNotFoundException("Transaction not found: " + id);
                });
        validateAccess(tx.getLink().getTerminalId(), principal, READ_ROLES);
        return mapToTransactionResponse(tx, actionsOf(tx, principal));
    }

    // Карта, RRN и код авторизации читаются из ответа эквайера, своих колонок нет намеренно.
    TransactionResponse mapToTransactionResponse(Transaction tx) {
        return mapToTransactionResponse(tx, null);
    }

    // Только для одной операции, не для списка.
    private OperationActions actionsOf(Transaction tx, UserPrincipal principal) {
        PaymentLink link = tx.getLink();
        Optional<Terminal> terminal = link != null ? terminalRepository.findById(link.getTerminalId()) : Optional.empty();
        return MoneyActions.decide(new MoneyActions.Facts(
                tx.getStatus(),
                link != null && link.getPaymentType() == PaymentType.DMS,
                tx.getAmount(),
                tx.getCapturedAmount(),
                tx.getRefundedAmount(),
                UserPrincipal.getRole(principal),
                terminal.isPresent(),
                terminal.map(providerCredentials::hasCredentials).orElse(false),
                attemptRepository.findById(tx.getId()).orElse(null),
                Instant.now()));
    }

    private TransactionResponse mapToTransactionResponse(Transaction tx, OperationActions actions) {
        Map<String, Object> resp = tx.getProviderResponse();
        TransactionFacts facts = ProviderOrderDetails.read(resp);

        return new TransactionResponse(
                tx.getId(),
                tx.getLink() != null ? tx.getLink().getId() : null,
                tx.getStatus().name(),
                tx.getAmount(),
                tx.getCapturedAmount(),
                tx.getRefundedAmount(),
                tx.getLink() != null ? tx.getLink().getCurrency() : "AZN",
                tx.getLink() != null ? tx.getLink().getDescription() : null,
                tx.getLink() != null ? tx.getLink().getMerchantOrderId() : null,
                tx.getLink() != null && tx.getLink().getPaymentType() != null ? tx.getLink().getPaymentType().name() : "SMS",
                tx.getLink() != null ? tx.getLink().getTerminalId() : null,
                tx.getRidByMerchant() != null ? tx.getRidByMerchant().toString() : null,
                facts.maskedCard(),
                facts.rrn(),
                facts.approvalCode(),
                tx.getCreatedAt(),
                tx.getLink() != null ? tx.getLink().getCustomerName() : null,
                tx.getLink() != null ? tx.getLink().getCustomerEmail() : null,
                tx.getLink() != null ? tx.getLink().getCustomerPhone() : null,
                tx.getClientIp(),
                tx.getUserAgent(),
                tx.getProviderOrderId(),
                statusHistoryOf(tx, resp),
                failureReasonOf(resp),
                actions
        );
    }

    // Только записанные события. STATUS — последним и лишь если статус ими не объяснён: после возврата updatedAt —
    // время возврата.
    private List<TransactionResponse.TransactionEvent> statusHistoryOf(Transaction tx, Map<String, Object> resp) {
        List<TransactionResponse.TransactionEvent> events = new ArrayList<>();

        if (tx.getCreatedAt() != null) {
            events.add(new TransactionResponse.TransactionEvent(
                    tx.getCreatedAt(), "CREATED", TransactionStatus.PENDING.name(), null, null));
        }

        Map<String, Object> capture = resp != null && resp.get(CAPTURE_KEY) instanceof Map<?, ?> m
                ? castRecord(m)
                : null;
        if (capture != null) {
            events.add(new TransactionResponse.TransactionEvent(
                    instantOf(capture.get("at")), "CAPTURED", TransactionStatus.SUCCESS.name(),
                    amountOf(capture.get("amount")), ProviderPayloads.scalarText(capture.get("ridByPmo"))));
        }

        BigDecimal base = refundableBase(tx);
        BigDecimal running = BigDecimal.ZERO;
        if (resp != null && resp.get(REFUNDS_KEY) instanceof List<?> refunds) {
            for (Object entry : refunds) {
                if (!(entry instanceof Map<?, ?> m)) {
                    continue;
                }
                Map<String, Object> refund = castRecord(m);
                BigDecimal amount = amountOf(refund.get("amount"));
                if (amount != null) {
                    running = running.add(amount);
                }
                TransactionStatus after = base != null && running.compareTo(base) >= 0
                        ? TransactionStatus.REFUNDED
                        : TransactionStatus.PARTIALLY_REFUNDED;
                events.add(new TransactionResponse.TransactionEvent(
                        instantOf(refund.get("at")), "REFUNDED", after.name(),
                        amount, ProviderPayloads.scalarText(refund.get("ridByPmo"))));
            }
        }

        // Событие без времени не показываем.
        events.removeIf(event -> event.at() == null);
        events.sort(Comparator.comparing(TransactionResponse.TransactionEvent::at));

        String current = tx.getStatus().name();
        boolean explained = !events.isEmpty()
                && events.get(events.size() - 1).status().equals(current);
        if (!explained && tx.getUpdatedAt() != null) {
            events.add(new TransactionResponse.TransactionEvent(
                    tx.getUpdatedAt(), "STATUS", current, null, null));
        }
        return events;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castRecord(Map<?, ?> raw) {
        return (Map<String, Object>) raw;
    }

    // Нечитаемое время не должно ронять карточку.
    private static Instant instantOf(Object raw) {
        String text = ProviderPayloads.scalarText(raw);
        if (text == null) {
            return null;
        }
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException e) {
            log.warn("Transaction event carries an unparseable timestamp {}; the event is dropped", text);
            return null;
        }
    }

    private static BigDecimal amountOf(Object raw) {
        String text = ProviderPayloads.scalarText(raw);
        if (text == null) {
            return null;
        }
        try {
            return new BigDecimal(text);
        } catch (NumberFormatException e) {
            log.warn("Transaction event carries an unparseable amount {}; the event keeps no amount", text);
            return null;
        }
    }

    private static String failureReasonOf(Map<String, Object> providerResponse) {
        Object reason = providerResponse != null ? providerResponse.get(DECLINE_REASON_KEY) : null;
        return reason != null ? String.valueOf(reason) : null;
    }

    // public для DashboardService: своих правил доступа у статистики быть не должно.
    public static final Set<Role> READ_ROLES = EnumSet.allOf(Role.class);

    // API_CLIENT сюда попадает только через внешний API, и только на свои терминалы: их сужает TerminalScope.
    private static final Set<Role> LINK_WRITE_ROLES = EnumSet.of(
            Role.SYSTEM_ADMIN, Role.COMPANY_HEAD, Role.COMPANY_MANAGER, Role.COMPANY_EMPLOYEE, Role.API_CLIENT);


    // Видят данные всех компаний.
    public static boolean isGlobalReader(Role role) {
        return role == Role.SYSTEM_ADMIN || role == Role.AUDITOR;
    }

    // Единственная проверка доступа по терминалу. Нет пользователя или роль неизвестна — отказ.
    private Terminal validateAccess(Integer terminalId, UserPrincipal principal, Set<Role> allowedRoles) {
        Role userRole = UserPrincipal.getRole(principal);
        String rawRole = UserPrincipal.getRawRole(principal);
        String companyId = UserPrincipal.getCompanyId(principal);

        log.debug("Validating terminal access: terminalId={}, role={}, companyId={}, allowedRoles={}", terminalId, rawRole, companyId, allowedRoles);
        if (userRole == null || !allowedRoles.contains(userRole)) {
            log.warn("Access denied. Role {} is not in allowed roles: {}", rawRole, allowedRoles);
            // Действие READ, как в directory: иначе поиск по журналу найдёт не все отказы.
            auditLogService.logDenied(AuditEntity.TERMINAL, String.valueOf(terminalId), AuditAction.READ,
                    UserPrincipal.getUsername(principal), companyId,
                    "Denied: role " + rawRole + " is not allowed to act on terminal " + terminalId);
            throw new InvalidStateException("Access denied: role " + rawRole + " is not authorized for this action");
        }
        Terminal terminal = terminalRepository.findById(terminalId)
                .orElseThrow(() -> {
                    log.warn("Terminal not found: {}", terminalId);
                    return new ResourceNotFoundException("Terminal not found: " + terminalId);
                });
        if (isGlobalReader(userRole)) {
            log.debug("Access granted. User is a global reader ({}).", userRole);
            return terminal;
        }
        if (companyId == null || !companyId.equals(terminal.getCompanyId())) {
            log.warn("Access denied. User companyId {} does not match terminal companyId {}", companyId, terminal.getCompanyId());
            auditLogService.logDenied(AuditEntity.TERMINAL, String.valueOf(terminalId), AuditAction.READ,
                    UserPrincipal.getUsername(principal), companyId,
                    "Denied: role " + rawRole + " of company " + companyId
                            + " attempted to act on terminal " + terminalId + " of another company");
            throw new InvalidStateException("Access denied to terminal: " + terminalId);
        }
        if (!terminalScope.allows(principal, terminal)) {
            // Отказ пишем с компанией терминала, чтобы его увидел руководитель.
            log.warn("Access denied. Terminal {} is not assigned to the employee", terminalId);
            auditLogService.logDenied(AuditEntity.TERMINAL, String.valueOf(terminalId), AuditAction.READ,
                    UserPrincipal.getUsername(principal), companyId,
                    "Denied: employee of company " + companyId + " attempted to act on terminal " + terminalId
                            + " not assigned to it");
            throw new InvalidStateException("Access denied to terminal: " + terminalId);
        }
        log.debug("Access granted for company: {}", companyId);
        return terminal;
    }

    private PaymentLink findLinkOrThrow(UUID id) {
        return paymentLinkRepository.findById(id)
                .orElseThrow(() -> {
                    log.warn("Payment link not found: {}", id);
                    return new ResourceNotFoundException("Payment link not found: " + id);
                });
    }
}
