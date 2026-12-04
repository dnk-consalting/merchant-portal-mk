package az.millikart.pbl.service;

import az.millikart.pbl.domain.PaymentLink;
import az.millikart.pbl.domain.PaymentLinkStatus;
import az.millikart.pbl.domain.Terminal;
import az.millikart.pbl.domain.Transaction;
import az.millikart.pbl.domain.TransactionStatus;
import az.millikart.pbl.domain.UsageType;
import az.millikart.common.exception.BusinessException;
import az.millikart.common.exception.ConflictException;
import az.millikart.common.exception.InvalidStateException;
import az.millikart.common.exception.ResourceNotFoundException;

import az.millikart.txpg.AcquiringClient;
import az.millikart.pbl.provider.ProviderOrderStatus.ProviderOrderOutcome;
import az.millikart.pbl.provider.ProviderOrders;
import az.millikart.txpg.dto.EcomCreateOrderResponse;
import az.millikart.pbl.dto.PaymentPageView;
import az.millikart.pbl.repository.CompanyRequisitesRepository;
import az.millikart.pbl.repository.CompanyRequisitesRepository.CompanyRequisites;
import az.millikart.pbl.repository.PaymentLinkRepository;
import az.millikart.pbl.repository.TerminalRepository;
import az.millikart.pbl.repository.TransactionRepository;
import az.millikart.pbl.service.PaymentLinkService.StatusRefresh;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.UriComponentsBuilder;

@Service
public class OpenLinkService {

    private static final Logger log = LoggerFactory.getLogger(OpenLinkService.class);

    // Старую попытку не гасить, а спросить эквайера: заказ ещё могут оплатить, а FAILED никто не проверяет — оплата
    // потеряется.
    private static final List<TransactionStatus> UNSETTLED_ATTEMPT_STATUSES = List.of(TransactionStatus.PENDING);

    private static final String HOLD_BLOCKED_MESSAGE = "Payment link has an authorized payment awaiting capture";

    // Неоплаченный заказ живёт у провайдера 10 минут, окно взято с запасом.
    private static final Duration LIVE_ORDER_WINDOW = Duration.ofMinutes(30);

    private static final String SESSION_OPEN_MESSAGE =
            "A payment session for this link is already open; complete it or try again in about 10 minutes";
    private static final String SESSION_UNCHECKED_MESSAGE =
            "The previous payment session for this link could not be checked; try again in a minute";

    // Ширина колонки. Длиннее обрезаем: иначе запись упадёт, когда заказ уже создан, и плательщик не попадёт на
    // оплату.
    private static final int USER_AGENT_MAX_LENGTH = 512;

    private final AcquiringClient acquiringClient;
    private final PaymentLinkRepository paymentLinkRepository;
    private final TransactionRepository transactionRepository;
    private final TerminalRepository terminalRepository;
    private final PaymentLinkService paymentLinkService;
    private final StatusChangeAudit statusChanges;
    private final ProviderCredentialsService providerCredentials;
    private final CompanyRequisitesRepository companyRequisites;
    private final String baseUrl;

    public OpenLinkService(AcquiringClient acquiringClient,
                           PaymentLinkRepository paymentLinkRepository,
                           TransactionRepository transactionRepository,
                           TerminalRepository terminalRepository,
                           PaymentLinkService paymentLinkService,
                           StatusChangeAudit statusChanges,
                           ProviderCredentialsService providerCredentials,
                           CompanyRequisitesRepository companyRequisites,
                           @Value("${pbl.base-url}") String baseUrl) {
        this.acquiringClient = acquiringClient;
        this.paymentLinkRepository = paymentLinkRepository;
        this.transactionRepository = transactionRepository;
        this.terminalRepository = terminalRepository;
        this.paymentLinkService = paymentLinkService;
        this.statusChanges = statusChanges;
        this.providerCredentials = providerCredentials;
        this.companyRequisites = companyRequisites;
        this.baseUrl = baseUrl;
    }

    // Только чтение: сюда ходят боты мессенджеров. Заказ, попытку и смену статуса не добавлять. Пусто — платить нельзя
    // или ссылки нет.
    @Transactional(readOnly = true)
    public Optional<PaymentPageView> paymentPage(UUID id) {
        Optional<PaymentLink> found = paymentLinkRepository.findById(id);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        PaymentLink link = found.get();
        Optional<Terminal> terminal = terminalRepository.findById(link.getTerminalId());
        boolean expired = link.getExpiresAt() != null && link.getExpiresAt().isBefore(Instant.now());
        if (terminal.isEmpty() || terminal.get().isBlocked() || link.getStatus() != PaymentLinkStatus.ACTIVE || expired) {
            return Optional.empty();
        }
        String merchantName = companyRequisites.findByCompanyId(terminal.get().getCompanyId())
                .map(CompanyRequisites::name)
                .orElse(null);
        return Optional.of(new PaymentPageView(merchantName, link.getAmount(), link.getCurrency(), link.getDescription()));
    }

    // Одна транзакция с замком: иначе ссылку оплатят дважды. Отказ её не откатывает: найденная оплата должна
    // сохраниться.
    @Transactional(noRollbackFor = {InvalidStateException.class, ConflictException.class, BusinessException.class})
    public String openAndBuildRedirect(UUID id, String clientIp, String userAgent) {
        // Время взять до замка: попытка, созданная позже, — от одновременного открытия.
        Instant openedAt = Instant.now();

        PaymentLink link = lockLinkOrThrow(id);

        // Терминал читать после замка ссылки: иначе платёж начнётся на только что заблокированном.
        Terminal terminal = loadTerminalOrThrow(link.getTerminalId(), id);
        if (terminal.isBlocked() || link.getStatus() == PaymentLinkStatus.SUSPENDED) {
            // Плательщику про блокировку терминала не сообщаем.
            log.warn("Refusing to open link {}: terminal {} is {}, link is {}",
                    id, terminal.getId(), terminal.getStatus(), link.getStatus());
            throw new InvalidStateException("Payment link is not available for payment");
        }

        if (link.getStatus() == PaymentLinkStatus.CANCELED
                || link.getStatus() == PaymentLinkStatus.COMPLETED) {
            log.warn("Payment link {} is not available in status: {}", id, link.getStatus());
            throw new InvalidStateException("Payment link is not available for payment (status: " + link.getStatus() + ")");
        }

        if (link.getExpiresAt() != null && link.getExpiresAt().isBefore(Instant.now())) {
            log.info("Payment link {} has expired, changing status to EXPIRED", id);
            // Сохранится и после отказа.
            statusChanges.link(link.getId(), terminal.getCompanyId(), link.getStatus(), PaymentLinkStatus.EXPIRED,
                    "opened by a payer after its expiry " + link.getExpiresAt());
            link.setStatus(PaymentLinkStatus.EXPIRED);
            paymentLinkRepository.save(link);
            throw new InvalidStateException("Payment link has expired");
        }
        if (link.getStatus() == PaymentLinkStatus.EXPIRED) {
            log.warn("Payment link {} has expired", id);
            throw new InvalidStateException("Payment link has expired");
        }

        // Прошлые попытки проверить до подсчёта мест: одну из них могли оплатить.
        List<Transaction> unsettled = unsettledAttempts(link, openedAt);
        // Это второй одновременный клик: новый заказ дал бы две оплаты по одной ссылке.
        if (!unsettled.isEmpty() && unsettled.getFirst().getCreatedAt() != null
                && unsettled.getFirst().getCreatedAt().isAfter(openedAt)) {
            log.warn("Refusing a duplicate open of link {}: attempt {} was registered while this request waited for the link lock",
                    id, unsettled.getFirst().getId());
            throw new ConflictException("A payment session for this link is already being opened");
        }
        boolean sessionOpen = false;
        boolean sessionUnchecked = false;
        for (Transaction attempt : unsettled) {
            Optional<ProviderOrderOutcome> outcome = refreshAtAcquirer(attempt, id).map(StatusRefresh::outcome);
            if (outcome.isPresent() && outcome.get() == ProviderOrderOutcome.NON_FINAL) {
                sessionOpen = true;
            } else if ((outcome.isEmpty() || outcome.get() == ProviderOrderOutcome.UNKNOWN)
                    && mayStillBeLive(attempt, openedAt)) {
                sessionUnchecked = true;
            }
        }

        // Холд занимает место в лимите, как и оплата.
        long occupiedSlots = transactionRepository.countByLinkIdAndStatusIn(id, TransactionStatus.SLOT_OCCUPYING_STATUSES);
        if (slotsTaken(link, occupiedSlots) && holdReleasedAtAcquirer(id)) {
            occupiedSlots = transactionRepository.countByLinkIdAndStatusIn(id, TransactionStatus.SLOT_OCCUPYING_STATUSES);
        }

        // Оплату от холда отличаем только ради текста отказа.
        if (link.getUsageType() == UsageType.SINGLE && occupiedSlots > 0) {
            if (transactionRepository.countByLinkIdAndStatusIn(id, TransactionStatus.PAID_STATUSES) > 0) {
                log.warn("Single-use payment link {} was already paid (a refund does not reopen it)", id);
                throw new InvalidStateException("Single-use payment link has already been used");
            }
            log.warn("Single-use payment link {} is held by an authorized payment awaiting capture", id);
            throw new InvalidStateException(HOLD_BLOCKED_MESSAGE);
        }
        // Пока жив первый заказ, второй не создавать: могут оплатить оба. Страницу первого провайдер повторно не
        // открывает.
        if (link.getUsageType() == UsageType.SINGLE && sessionOpen) {
            log.warn("Refusing to open single-use link {}: an earlier payment session is still open at the acquirer", id);
            throw new ConflictException(SESSION_OPEN_MESSAGE);
        }
        if (link.getUsageType() == UsageType.SINGLE && sessionUnchecked) {
            log.warn("Refusing to open single-use link {}: an earlier payment session younger than {} could not be "
                    + "checked at the acquirer", id, LIVE_ORDER_WINDOW);
            throw new ConflictException(SESSION_UNCHECKED_MESSAGE);
        }
        if (link.getUsageType() == UsageType.MULTIPLE && link.getMaxPayments() != null && occupiedSlots >= link.getMaxPayments()) {
            long paidPayments = transactionRepository.countByLinkIdAndStatusIn(id, TransactionStatus.PAID_STATUSES);
            if (paidPayments >= link.getMaxPayments()) {
                log.info("Payment link {} has reached max payments limit: {}, setting status to COMPLETED", id, link.getMaxPayments());
                statusChanges.link(link.getId(), terminal.getCompanyId(), link.getStatus(), PaymentLinkStatus.COMPLETED,
                        "opened by a payer with all " + link.getMaxPayments() + " payments made");
                link.setStatus(PaymentLinkStatus.COMPLETED);
                paymentLinkRepository.save(link);
                throw new InvalidStateException("Payment link has reached its usage limit");
            }
            log.warn("Payment link {} has {} of {} slots taken, {} of them by payments awaiting capture",
                    id, occupiedSlots, link.getMaxPayments(), occupiedSlots - paidPayments);
            throw new InvalidStateException(HOLD_BLOCKED_MESSAGE);
        }

        UUID ridByMerchant = UUID.randomUUID();

        log.debug("Registering an order at the provider for link {}, terminal {}, ridByMerchant {}", id, terminal.getId(), ridByMerchant);

        String hppRedirectUrl = UriComponentsBuilder.fromUriString(baseUrl)
                .path("/api/v1/payment-links/redirect/{tx}")
                .buildAndExpand(ridByMerchant.toString())
                .toUriString();

        log.debug("Using redirect URL for provider: {}", hppRedirectUrl);

        EcomCreateOrderResponse response = acquiringClient.createEcomOrder(ProviderOrders.of(link), providerCredentials.forTerminal(terminal),
                providerCredentials.terminalRidOf(terminal), ridByMerchant, hppRedirectUrl);
        if (response == null || response.order() == null) {
            log.error("Failed to register order at provider for ridByMerchant: {}", ridByMerchant);
            throw new BusinessException("Failed to register order with provider");
        }

        Transaction transaction = Transaction.builder()
                .link(link)
                .ridByMerchant(ridByMerchant)
                .providerOrderId(String.valueOf(response.order().id()))
                .providerPassword(response.order().password())
                .amount(link.getAmount())
                .status(TransactionStatus.PENDING)
                .clientIp(clientIp)
                .userAgent(fitUserAgent(userAgent))
                // Пароль заказа сюда не класть.
                .providerResponse(Map.of(
                        "hppUrl", response.order().hppUrl(),
                        "id", response.order().id(),
                        "status", response.order().status()
                ))
                .build();
        transactionRepository.save(transaction);
        log.info("Link {} opened: attempt {}, provider order {}, terminal {}, user agent: {}",
                id, transaction.getId(), response.order().id(), terminal.getId(), transaction.getUserAgent());

        // В адресе пароль заказа: в лог — только через ProviderPayloads.urlForLog.
        return response.order().hppUrl() + "?id=" + response.order().id() + "&password=" + response.order().password();
    }

    // Не разрезать символ из двух частей: в базу попал бы мусор.
    private static String fitUserAgent(String userAgent) {
        if (userAgent == null || userAgent.length() <= USER_AGENT_MAX_LENGTH) {
            return userAgent;
        }
        int end = Character.isHighSurrogate(userAgent.charAt(USER_AGENT_MAX_LENGTH - 1))
                ? USER_AGENT_MAX_LENGTH - 1
                : USER_AGENT_MAX_LENGTH;
        return userAgent.substring(0, end);
    }

    private static boolean slotsTaken(PaymentLink link, long occupiedSlots) {
        return (link.getUsageType() == UsageType.SINGLE && occupiedSlots > 0)
                || (link.getUsageType() == UsageType.MULTIPLE && link.getMaxPayments() != null
                        && occupiedSlots >= link.getMaxPayments());
    }

    // У одноразовой — все недавние попытки: любую могли оплатить. У многоразовой — только последняя: опрос всех
    // задержал бы плательщиков.
    private List<Transaction> unsettledAttempts(PaymentLink link, Instant openedAt) {
        Optional<Transaction> latest = transactionRepository
                .findFirstByLinkIdAndStatusInOrderByCreatedAtDesc(link.getId(), UNSETTLED_ATTEMPT_STATUSES);
        if (latest.isEmpty() || link.getUsageType() != UsageType.SINGLE) {
            return latest.map(List::of).orElse(List.of());
        }
        List<Transaction> recent = transactionRepository.findByLinkIdAndStatusInAndCreatedAtAfterOrderByCreatedAtDesc(
                link.getId(), UNSETTLED_ATTEMPT_STATUSES, openedAt.minus(LIVE_ORDER_WINDOW));
        return recent.isEmpty() ? List.of(latest.get()) : recent;
    }

    private static boolean mayStillBeLive(Transaction attempt, Instant openedAt) {
        return attempt.getCreatedAt() == null || attempt.getCreatedAt().isAfter(openedAt.minus(LIVE_ORDER_WINDOW));
    }

    // Банк мог уже снять холд: проверяем, чтобы не отказать зря. true — холда больше нет.
    private boolean holdReleasedAtAcquirer(UUID linkId) {
        return transactionRepository
                .findFirstByLinkIdAndStatusInOrderByCreatedAtDesc(linkId, List.of(TransactionStatus.AUTHORIZED))
                .map(hold -> refreshAtAcquirer(hold, linkId)
                        .map(refresh -> refresh.transaction().getStatus() != TransactionStatus.AUTHORIZED)
                        .orElse(false))
                .orElse(false);
    }

    // Пусто — эквайер не ответил, попытка остаётся как была.
    private Optional<StatusRefresh> refreshAtAcquirer(Transaction attempt, UUID linkId) {
        try {
            StatusRefresh refresh = paymentLinkService.refreshStatus(attempt);
            log.info("Attempt {} of link {} is {} at the acquirer", attempt.getId(), linkId,
                    refresh.transaction().getStatus());
            return Optional.of(refresh);
        } catch (RuntimeException e) {
            log.warn("Could not refresh attempt {} of link {} at the acquirer: {}; leaving it {}",
                    attempt.getId(), linkId, e.getMessage(), attempt.getStatus());
            return Optional.empty();
        }
    }

    // Второе одновременное открытие сразу получает 409.
    private PaymentLink lockLinkOrThrow(UUID id) {
        return paymentLinkRepository.findWithLockById(id)
                .orElseThrow(() -> {
                    log.warn("Payment link not found for ID: {}", id);
                    return new ResourceNotFoundException("Payment link not found: " + id);
                });
    }

    // Вызывать только после замка ссылки.
    private Terminal loadTerminalOrThrow(Integer terminalId, UUID linkId) {
        return terminalRepository.findById(terminalId)
                .orElseThrow(() -> {
                    log.error("Terminal {} configuration is missing for link {}", terminalId, linkId);
                    return new BusinessException("Terminal configuration is not configured");
                });
    }
}
