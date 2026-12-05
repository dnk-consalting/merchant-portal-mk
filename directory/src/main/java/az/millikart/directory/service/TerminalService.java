package az.millikart.directory.service;

import az.millikart.common.dto.PagedResponse;
import az.millikart.common.exception.BusinessException;
import az.millikart.common.exception.InvalidStateException;
import az.millikart.directory.domain.Company;
import az.millikart.directory.domain.Terminal;
import az.millikart.directory.domain.TerminalStatus;
import az.millikart.directory.domain.TerminalStatusSource;
import az.millikart.directory.dto.CreateTerminalRequest;
import az.millikart.directory.dto.ProviderTerminalOption;
import az.millikart.directory.dto.TerminalOptionResponse;
import az.millikart.directory.dto.TerminalResponse;
import az.millikart.directory.dto.UpdateTerminalRequest;
import az.millikart.directory.repository.CompanyRepository;
import az.millikart.directory.repository.EmployeeTerminalRepository;
import az.millikart.directory.repository.PaymentLinkStatusRepository;
import az.millikart.directory.repository.ProviderLoginSnapshotRepository;
import az.millikart.directory.repository.ProviderTerminalStatusRepository;
import az.millikart.directory.repository.TerminalRepository;
import az.millikart.common.audit.AuditAction;
import az.millikart.common.audit.AuditEntity;
import az.millikart.common.audit.AuditEvent;
import az.millikart.common.audit.AuditLogService;
import az.millikart.common.search.SearchTerms;
import az.millikart.common.security.Role;
import az.millikart.common.security.UserPrincipal;
import java.time.Instant;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TerminalService {

    private static final Logger log = LoggerFactory.getLogger(TerminalService.class);

    private static final Set<Role> TERMINAL_WRITE_ROLES =
            EnumSet.of(Role.SYSTEM_ADMIN, Role.COMPANY_HEAD, Role.COMPANY_MANAGER);

    // Для отказа в заведении: номера у терминала ещё нет.
    private static final String NEW_TERMINAL = "NEW";

    private final TerminalRepository terminalRepository;
    private final CompanyRepository companyRepository;
    private final PaymentLinkStatusRepository paymentLinkStatusRepository;
    private final ProviderTerminalStatusRepository providerTerminals;
    private final ProviderLoginSnapshotRepository providerLogins;
    private final AuditLogService auditLogService;
    private final ApplicationEventPublisher eventPublisher;
    private final EmployeeTerminalRepository employeeTerminals;

    // Несуществующий номер: список передаётся в запрос, даже когда не нужен.
    private static final List<Integer> NO_TERMINAL_FILTER = List.of(Integer.MIN_VALUE);

    public TerminalService(TerminalRepository terminalRepository,
                           CompanyRepository companyRepository,
                           PaymentLinkStatusRepository paymentLinkStatusRepository,
                           ProviderTerminalStatusRepository providerTerminals,
                           ProviderLoginSnapshotRepository providerLogins,
                           AuditLogService auditLogService,
                           ApplicationEventPublisher eventPublisher,
                           EmployeeTerminalRepository employeeTerminals) {
        this.terminalRepository = terminalRepository;
        this.companyRepository = companyRepository;
        this.paymentLinkStatusRepository = paymentLinkStatusRepository;
        this.providerTerminals = providerTerminals;
        this.providerLogins = providerLogins;
        this.auditLogService = auditLogService;
        this.eventPublisher = eventPublisher;
        this.employeeTerminals = employeeTerminals;
    }

    // Только SYSTEM_ADMIN и только из справочника провайдера.
    @Transactional
    public TerminalResponse createTerminal(CreateTerminalRequest request, UserPrincipal principal) {
        String actorUsername = UserPrincipal.getUsername(principal);
        String merchantRid = request.merchantRid().trim();

        log.info("Request to create terminal: merchantRid={}, companyId={}", merchantRid, request.companyId());

        if (UserPrincipal.getRole(principal) != Role.SYSTEM_ADMIN) {
            auditLogService.logDenied(AuditEntity.TERMINAL, NEW_TERMINAL, AuditAction.CREATE, actorUsername,
                    UserPrincipal.getCompanyId(principal), "Denied: role " + UserPrincipal.getRawRole(principal)
                            + " attempted to create a terminal for company " + request.companyId());
            if (UserPrincipal.getRole(principal) == Role.AUDITOR) {
                throw new InvalidStateException("Access denied: AUDITOR is read-only");
            }
            throw new InvalidStateException("Access denied");
        }

        Company company = liveCompany(request.companyId());

        // Один терминал провайдера — одна наша компания: кто первым завёл, того и терминал.
        terminalRepository.findByMerchantRid(merchantRid).ifPresent(existing -> {
            throw new BusinessException("Provider terminal " + merchantRid
                    + " is already linked to terminal " + existing.getId());
        });
        // Название и логин — только от провайдера: введённые руками разойдутся с ним.
        ProviderTerminalStatusRepository.ProviderTerminalRow row = providerTerminals
                .findByRid(merchantRid)
                .orElseThrow(() -> new BusinessException(
                        "Provider terminal " + merchantRid + " is not in the synchronised list"));
        if (row.title() == null || row.title().isBlank() || row.gatewayLogin() == null
                || row.terminalRid() == null || row.terminalRid().isBlank()) {
            throw new BusinessException("Provider terminal " + merchantRid
                    + " has no name, login or terminal number in the synchronised list");
        }
        // Выключенный у провайдера платежей не примет. Форма его не предлагает, проверка — для прямых запросов к API.
        if (!row.active()) {
            throw new BusinessException("Provider terminal " + merchantRid + " is not active at the provider");
        }
        if (!merchantsOfCompanyLogin(company).contains(merchantRid)) {
            throw new BusinessException("Provider terminal " + merchantRid
                    + " does not belong to the multimerchant login of company " + company.getId());
        }

        // Номер берём последним, чтобы отказ его не тратил.
        Terminal terminal = Terminal.builder()
                .id(Math.toIntExact(terminalRepository.nextId()))
                .name(row.title())
                .login(row.gatewayLogin())
                .terminalRid(row.terminalRid())
                .companyId(request.companyId())
                .merchantRid(merchantRid)
                .dmsAllowed(request.dmsAllowed() == null || request.dmsAllowed())
                .createdBy(actorUsername)
                .updatedBy(actorUsername)
                .build();

        terminal = terminalRepository.saveAndFlush(terminal);

        eventPublisher.publishEvent(AuditEvent.of(
                AuditEntity.TERMINAL,
                terminal.getId().toString(),
                AuditAction.CREATE,
                actorUsername,
                terminal.getCompanyId(),
                "Created terminal: " + terminal.getName() + " for company " + terminal.getCompanyId()
                        + (terminal.isDmsAllowed() ? "" : ", DMS links forbidden")
        ));

        return mapToResponse(terminal);
    }

    // Сортировка заканчивается id, иначе терминалы с равным именем прыгают между страницами. Компания — в том же
    // запросе: поиск не найдёт чужой терминал.
    @Transactional(readOnly = true)
    public PagedResponse<TerminalResponse> listTerminals(Pageable pageable, UserPrincipal principal,
                                                         String search) {
        Pageable byName = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(),
                Sort.by(Sort.Order.asc("name"), Sort.Order.asc("id")));

        String companyScope = isGlobalReader(principal) ? null : requireOwnCompany(principal);
        Set<Integer> assigned = employeeScope(principal, companyScope);
        if (assigned != null && assigned.isEmpty()) {
            return PagedResponse.of(Page.empty(byName), List.of());
        }
        Page<Terminal> page = terminalRepository.search(companyScope, assigned != null,
                assigned != null ? assigned : NO_TERMINAL_FILTER, SearchTerms.toLikePattern(search), byName);

        return PagedResponse.of(page, page.getContent().stream()
                .map(this::mapToResponse)
                .collect(Collectors.toList()));
    }

    // Заблокированные отдаём нарочно: без них старые платежи остались бы без подписи терминала.
    @Transactional(readOnly = true)
    public List<TerminalOptionResponse> listTerminalOptions(UserPrincipal principal) {
        List<Terminal> terminals;
        if (isGlobalReader(principal)) {
            terminals = terminalRepository.findAllByOrderByNameAscIdAsc();
        } else {
            String companyId = requireOwnCompany(principal);
            Set<Integer> assigned = employeeScope(principal, companyId);
            terminals = terminalRepository.findAllByCompanyIdOrderByNameAscIdAsc(companyId).stream()
                    .filter(t -> assigned == null || assigned.contains(t.getId()))
                    .toList();
        }

        return terminals.stream()
                .map(t -> new TerminalOptionResponse(t.getId(), t.getName(), t.getLogin(), t.getTerminalRid(), t.getStatus(),
                        t.getCompanyId(), t.isDmsAllowed()))
                .collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public List<ProviderTerminalOption> listProviderTerminals(String companyId, UserPrincipal principal) {
        if (UserPrincipal.getRole(principal) != Role.SYSTEM_ADMIN) {
            auditLogService.logDenied(AuditEntity.TERMINAL, "ALL", AuditAction.LIST,
                    UserPrincipal.getUsername(principal), UserPrincipal.getCompanyId(principal),
                    "Denied: role " + UserPrincipal.getRawRole(principal) + " attempted to list provider terminals");
            throw new InvalidStateException("Access denied");
        }
        if (companyId == null || companyId.isBlank()) {
            throw new BusinessException("companyId is required");
        }
        Company company = liveCompany(companyId);
        Set<String> merchants = merchantsOfCompanyLogin(company);
        Set<String> linked = new HashSet<>(terminalRepository.findAllMerchantRids());
        return providerTerminals.rowsByRid().values().stream()
                .filter(row -> row.active() && merchants.contains(row.rid()) && !linked.contains(row.rid())
                        && row.terminalRid() != null && !row.terminalRid().isBlank())
                .sorted(Comparator.comparing((ProviderTerminalStatusRepository.ProviderTerminalRow row) ->
                        row.title() != null ? row.title() : "").thenComparing(ProviderTerminalStatusRepository.ProviderTerminalRow::rid))
                .map(row -> new ProviderTerminalOption(row.rid(), row.title(), row.login(), row.terminalRid()))
                .toList();
    }

    // Удалённая компания — как несуществующая.
    private Company liveCompany(String companyId) {
        return companyRepository.findById(companyId)
                .filter(found -> !CompanyService.STATUS_DELETED.equals(found.getStatus()))
                .orElseThrow(() -> new BusinessException("Company with ID '" + companyId + "' not found"));
    }

    // Только мерчанты логина компании: иначе она ходила бы к провайдеру за чужого мерчанта.
    private Set<String> merchantsOfCompanyLogin(Company company) {
        String providerLogin = company.getProviderLogin();
        if (providerLogin == null || !providerLogin.startsWith(CompanyService.MULTI_MERCHANT_PREFIX)) {
            return Set.of();
        }
        return providerLogins.activeMerchantRidsOf(providerLogin.substring(CompanyService.MULTI_MERCHANT_PREFIX.length()));
    }

    // Терминалы, назначенные сотруднику в его компании; null — роль видит всю компанию.
    private Set<Integer> employeeScope(UserPrincipal principal, String companyId) {
        if (UserPrincipal.getRole(principal) != Role.COMPANY_EMPLOYEE) {
            return null;
        }
        return employeeTerminals.assignedTerminalIds(UserPrincipal.getUserId(principal), companyId);
    }

    // Не только проверка: роль без права на список получает отказ здесь.
    private boolean isGlobalReader(UserPrincipal principal) {
        Role actorRole = UserPrincipal.getRole(principal);
        if (actorRole == Role.SYSTEM_ADMIN || actorRole == Role.AUDITOR) {
            return true;
        }
        if (actorRole == Role.COMPANY_HEAD || actorRole == Role.COMPANY_MANAGER
                || actorRole == Role.COMPANY_EMPLOYEE) {
            return false;
        }
        auditLogService.logDenied(AuditEntity.TERMINAL, "ALL", AuditAction.LIST,
                UserPrincipal.getUsername(principal), UserPrincipal.getCompanyId(principal),
                "Denied: role " + UserPrincipal.getRawRole(principal)
                        + " attempted to list terminals");
        throw new InvalidStateException("Access denied");
    }

    private String requireOwnCompany(UserPrincipal principal) {
        String actorCompanyId = UserPrincipal.getCompanyId(principal);
        if (actorCompanyId == null) {
            auditLogService.logDenied(AuditEntity.TERMINAL, "ALL", AuditAction.LIST,
                    UserPrincipal.getUsername(principal), null,
                    "Denied: " + UserPrincipal.getRole(principal)
                            + " without a company attempted to list terminals");
            throw new InvalidStateException("Access denied: User not assigned to a company");
        }
        return actorCompanyId;
    }

    @Transactional(readOnly = true)
    public TerminalResponse getTerminal(Integer id, UserPrincipal principal) {
        Terminal terminal = terminalRepository.findById(id)
                .orElseThrow(() -> new BusinessException("Terminal not found"));

        validateReadAccessToCompany(terminal.getCompanyId(), principal, String.valueOf(id));
        Set<Integer> assigned = employeeScope(principal, terminal.getCompanyId());
        if (assigned != null && !assigned.contains(terminal.getId())) {
            // Терминал не назначен сотруднику: отказ пишем с его компанией, чтобы руководитель его увидел.
            auditLogService.logDenied(AuditEntity.TERMINAL, String.valueOf(id), AuditAction.READ,
                    UserPrincipal.getUsername(principal), UserPrincipal.getCompanyId(principal),
                    "Denied: employee attempted to read terminal " + id + " not assigned to it");
            throw new InvalidStateException("Access denied");
        }
        return mapToResponse(terminal);
    }

    @Transactional
    public TerminalResponse updateTerminal(Integer id, UpdateTerminalRequest request, UserPrincipal principal) {
        String actorUsername = UserPrincipal.getUsername(principal);

        Terminal terminal = terminalRepository.findById(id)
                .orElseThrow(() -> new BusinessException("Terminal not found"));

        validateWriteAccessToCompany(terminal.getCompanyId(), principal,
                String.valueOf(id), AuditAction.UPDATE,
                "update terminal " + id + " of company " + terminal.getCompanyId());

        StringBuilder changes = new StringBuilder();
        if (request.name() != null && !request.name().isBlank() && !request.name().equals(terminal.getName())) {
            // Название — от провайдера: ручную правку сверка вернула бы через 15 минут.
            if (terminal.getMerchantRid() != null) {
                throw new BusinessException("Terminal " + id + " takes its name from the provider directory; "
                        + "rename it at the provider");
            }
            changes.append("Name changed from '").append(terminal.getName()).append("' to '").append(request.name()).append("'. ");
            terminal.setName(request.name());
        }
        // Та же компания — не перенос: иначе терминал удалённой компании нельзя было бы заблокировать.
        if (request.companyId() != null && !request.companyId().isBlank()
                && !request.companyId().equals(terminal.getCompanyId())) {
            validateWriteAccessToCompany(request.companyId(), principal,
                    String.valueOf(id), AuditAction.UPDATE,
                    "move terminal " + id + " to company " + request.companyId());
            Company target = liveCompany(request.companyId());
            // Иначе ссылки ушли бы к провайдеру с логином, который этого мерчанта не знает, а платежи остались бы в
            // выписке прежней компании.
            if (terminal.getMerchantRid() == null || !merchantsOfCompanyLogin(target).contains(terminal.getMerchantRid())) {
                throw new BusinessException("Terminal " + id + " cannot be moved to company " + target.getId()
                        + ": its provider merchant is not linked to the multimerchant login of that company");
            }
            changes.append("CompanyId changed from '").append(terminal.getCompanyId()).append("' to '").append(request.companyId()).append("'. ");
            terminal.setCompanyId(request.companyId());
            // Сотрудникам прежней компании терминал больше не принадлежит.
            int dropped = employeeTerminals.dropAssignmentsOf(terminal.getId());
            if (dropped > 0) {
                changes.append("Unassigned from ").append(dropped).append(" employee(s) of the previous company. ");
            }
        }

        // DMS меняет только SYSTEM_ADMIN: это возможность терминала у провайдера. Уже созданные DMS-ссылки запрет не
        // трогает.
        if (request.dmsAllowed() != null && request.dmsAllowed() != terminal.isDmsAllowed()) {
            if (UserPrincipal.getRole(principal) != Role.SYSTEM_ADMIN) {
                auditLogService.logDenied(AuditEntity.TERMINAL, String.valueOf(id), AuditAction.UPDATE, actorUsername,
                        UserPrincipal.getCompanyId(principal), "Denied: role " + UserPrincipal.getRawRole(principal)
                                + " attempted to change DMS links of terminal " + id);
                throw new InvalidStateException("Only a system administrator can allow or forbid DMS links on a terminal");
            }
            changes.append("DMS links changed from ").append(terminal.isDmsAllowed() ? "allowed" : "forbidden")
                    .append(" to ").append(request.dmsAllowed() ? "allowed" : "forbidden").append(". ");
            terminal.setDmsAllowed(request.dmsAllowed());
        }

        // Статус — последним: он меняет и ссылки. Тот же статус — не изменение, иначе каждое сохранение снова
        // приостанавливало бы ссылки.
        String statusChange = null;
        if (request.status() != null && request.status() != terminal.getStatus()) {
            // Выключенный сверкой включает только она: у провайдера он не работает, и платежи по ссылкам не прошли бы.
            if (request.status() == TerminalStatus.ACTIVE
                    && terminal.getStatus() == TerminalStatus.BLOCKED
                    && terminal.getStatusSource() == TerminalStatusSource.PROVIDER) {
                auditLogService.logDenied(AuditEntity.TERMINAL, String.valueOf(id), AuditAction.UNBLOCK,
                        actorUsername, terminal.getCompanyId(),
                        "Denied: terminal " + id + " was blocked by the provider sync and cannot be "
                                + "unblocked by hand");
                throw new InvalidStateException("Terminal " + id + " is out of service at the provider "
                        + "and will be unblocked automatically once the provider brings it back");
            }
            statusChange = applyStatusChange(terminal, request.status());
            // Ручную блокировку сверка не снимает.
            terminal.setStatusSource(TerminalStatusSource.MANUAL);
            changes.append(statusChange).append(". ");
        }

        // Если ничего не изменилось, не пишем ни журнал, ни updated_by.
        if (changes.isEmpty()) {
            return mapToResponse(terminal);
        }

        terminal.setUpdatedBy(actorUsername);
        terminal = terminalRepository.saveAndFlush(terminal);

        eventPublisher.publishEvent(AuditEvent.of(
                AuditEntity.TERMINAL,
                terminal.getId().toString(),
                AuditAction.UPDATE,
                actorUsername,
                terminal.getCompanyId(),
                changes.toString()
        ));

        // Отдельная запись — единственный след массовой правки ссылок, число затронутых в ней обязательно.
        if (statusChange != null) {
            eventPublisher.publishEvent(AuditEvent.of(
                    AuditEntity.TERMINAL,
                    terminal.getId().toString(),
                    request.status() == TerminalStatus.BLOCKED ? AuditAction.BLOCK : AuditAction.UNBLOCK,
                    actorUsername,
                    terminal.getCompanyId(),
                    statusChange
            ));
        }

        return mapToResponse(terminal);
    }

    // Ссылки меняем в той же транзакции: заблокированный терминал с живыми ссылками недопустим.
    private String applyStatusChange(Terminal terminal, TerminalStatus target) {
        Integer terminalId = terminal.getId();
        terminal.setStatus(target);

        if (target == TerminalStatus.BLOCKED) {
            int suspended = paymentLinkStatusRepository.suspendActiveLinks(terminalId);
            log.info("Blocked terminal {}: suspended {} active payment links", terminalId, suspended);
            return "Blocked terminal " + terminalId + ", suspended " + suspended + " links";
        }

        // Истёкшие за время блокировки — в EXPIRED, а не в ACTIVE.
        Instant now = Instant.now();
        int resumed = paymentLinkStatusRepository.resumeSuspendedLinks(terminalId, now);
        int expired = paymentLinkStatusRepository.expireSuspendedLinks(terminalId, now);
        log.info("Unblocked terminal {}: reactivated {} payment links, expired {}", terminalId, resumed, expired);
        return "Unblocked terminal " + terminalId + ", resumed " + resumed + " links, expired " + expired + " links";
    }

    private void validateReadAccessToCompany(String targetCompanyId, UserPrincipal principal, String entityId) {
        Role actorRole = UserPrincipal.getRole(principal);
        String actorCompanyId = UserPrincipal.getCompanyId(principal);
        if (actorRole == Role.SYSTEM_ADMIN || actorRole == Role.AUDITOR) {
            return;
        }
        // Незнакомой роли отказываем и в своей компании.
        if (actorRole != null && targetCompanyId != null && targetCompanyId.equals(actorCompanyId)) {
            return;
        }
        // Отказ пишется с компанией того, кто пытался, а не той, к которой он обращался.
        auditLogService.logDenied(AuditEntity.TERMINAL, entityId, AuditAction.READ,
                UserPrincipal.getUsername(principal), actorCompanyId,
                "Denied: role " + UserPrincipal.getRawRole(principal) + " of company " + actorCompanyId
                        + " attempted to read terminal " + entityId + " of company " + targetCompanyId);
        throw new InvalidStateException("Access denied");
    }

    private void validateWriteAccessToCompany(String targetCompanyId, UserPrincipal principal,
                                              String entityId, String action, String attempt) {
        Role actorRole = UserPrincipal.getRole(principal);
        String actorCompanyId = UserPrincipal.getCompanyId(principal);
        // Роль проверять до companyId: иначе сотрудник и незнакомая роль смогут править терминалы своей компании.
        boolean allowed;
        if (actorRole == Role.AUDITOR || actorRole == null || !TERMINAL_WRITE_ROLES.contains(actorRole)) {
            allowed = false;
        } else if (actorRole == Role.SYSTEM_ADMIN) {
            allowed = true;
        } else {
            allowed = targetCompanyId != null && targetCompanyId.equals(actorCompanyId);
        }
        if (allowed) {
            return;
        }
        auditLogService.logDenied(AuditEntity.TERMINAL, entityId, action,
                UserPrincipal.getUsername(principal), actorCompanyId,
                "Denied: role " + UserPrincipal.getRawRole(principal) + " of company " + actorCompanyId
                        + " attempted to " + attempt);
        if (actorRole == Role.AUDITOR) {
            throw new InvalidStateException("Access denied: AUDITOR is read-only");
        }
        throw new InvalidStateException("Access denied");
    }

    private TerminalResponse mapToResponse(Terminal terminal) {
        return new TerminalResponse(
                terminal.getId(),
                terminal.getName(),
                terminal.getLogin(),
                terminal.getTerminalRid(),
                terminal.getMerchantRid() != null,
                terminal.getCompanyId(),
                terminal.getStatus(),
                terminal.isDmsAllowed(),
                terminal.getCreatedBy(),
                terminal.getCreatedAt(),
                terminal.getUpdatedBy(),
                terminal.getUpdatedAt()
        );
    }
}
