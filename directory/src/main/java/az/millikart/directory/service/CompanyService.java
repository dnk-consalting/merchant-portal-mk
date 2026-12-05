package az.millikart.directory.service;

import az.millikart.directory.domain.Company;
import az.millikart.directory.domain.Terminal;
import az.millikart.directory.dto.CompanyResponse;
import az.millikart.directory.dto.CreateCompanyRequest;
import az.millikart.directory.dto.ProviderLoginOption;
import az.millikart.directory.dto.UpdateCompanyRequest;
import az.millikart.common.dto.PagedResponse;
import az.millikart.common.exception.BusinessException;
import az.millikart.common.exception.ConflictException;
import az.millikart.common.exception.InvalidStateException;
import az.millikart.directory.repository.CompanyRepository;
import az.millikart.directory.repository.ProviderLoginSnapshotRepository;
import az.millikart.directory.repository.TerminalRepository;

import az.millikart.common.audit.AuditAction;
import az.millikart.common.audit.AuditEntity;
import az.millikart.common.audit.AuditEvent;
import az.millikart.common.audit.AuditLogService;
import az.millikart.common.search.SearchTerms;
import az.millikart.common.security.CredentialCipher;
import az.millikart.common.security.Role;
import az.millikart.common.security.UserPrincipal;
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
public class CompanyService {

    private static final Logger log = LoggerFactory.getLogger(CompanyService.class);

    private static final String STATUS_ACTIVE = "ACTIVE";
    private static final String STATUS_INACTIVE = "INACTIVE";

    // Мягкое удаление: такую компанию показываем как несуществующую.
    static final String STATUS_DELETED = "DELETED";

    // Логин компании к провайдеру — только с этим префиксом.
    static final String MULTI_MERCHANT_PREFIX = "MultiMerchantSys/";
    private static final String PROVIDER_ACTIVE = "Active";

    private final CompanyRepository companyRepository;
    private final AuditLogService auditLogService;
    private final ApplicationEventPublisher eventPublisher;
    private final CredentialCipher credentialCipher;
    private final ProviderLoginSnapshotRepository providerLogins;
    private final TerminalRepository terminalRepository;

    public CompanyService(CompanyRepository companyRepository,
                          AuditLogService auditLogService,
                          ApplicationEventPublisher eventPublisher,
                          CredentialCipher credentialCipher,
                          ProviderLoginSnapshotRepository providerLogins,
                          TerminalRepository terminalRepository) {
        this.companyRepository = companyRepository;
        this.auditLogService = auditLogService;
        this.eventPublisher = eventPublisher;
        this.credentialCipher = credentialCipher;
        this.providerLogins = providerLogins;
        this.terminalRepository = terminalRepository;
    }

    @Transactional
    public CompanyResponse createCompany(CreateCompanyRequest request, UserPrincipal principal) {
        String actorUsername = UserPrincipal.getUsername(principal);
        Role actorRole = UserPrincipal.getRole(principal);

        log.info("Request to create company: id={}, name={}", request.id(), request.name());

        if (actorRole != Role.SYSTEM_ADMIN) {
            // Отказ пишется с компанией того, кто пытался, а не той, к которой он обращался.
            auditLogService.logDenied(AuditEntity.COMPANY, request.id(), AuditAction.CREATE, actorUsername,
                    UserPrincipal.getCompanyId(principal),
                    "Denied: role " + UserPrincipal.getRawRole(principal)
                            + " attempted to create company '" + request.name() + "'");
            throw new InvalidStateException("Access denied: Only SYSTEM_ADMIN can create companies");
        }

        if (companyRepository.existsById(request.id())) {
            throw new BusinessException("Company with ID '" + request.id() + "' already exists");
        }
        requireActiveMultiMerchantLogin(request.providerLogin());
        requireFreeProviderLogin(request.providerLogin(), null);

        Company company = Company.builder()
                .id(request.id())
                .name(request.name())
                .providerLogin(request.providerLogin())
                .providerPassword(credentialCipher.encrypt(request.providerPassword()))
                .taxId(request.taxId())
                .status(STATUS_ACTIVE)
                .createdBy(actorUsername)
                .updatedBy(actorUsername)
                .build();

        // Нужен flush: без него даты в ответе будут пустыми.
        company = companyRepository.saveAndFlush(company);

        eventPublisher.publishEvent(AuditEvent.of(
                AuditEntity.COMPANY,
                company.getId(),
                AuditAction.CREATE,
                actorUsername,
                company.getId(),
                "Created company: " + company.getName() + ", provider login " + company.getProviderLogin()
                        + (company.getTaxId() != null ? ", tax ID " + company.getTaxId() : "")
        ));

        return mapToResponse(company, actorRole);
    }

    // Сортировка заканчивается id: имена не уникальны, и компания попала бы на две страницы или ни на одну. Фильтры —
    // в запросе, не в памяти.
    @Transactional(readOnly = true)
    public PagedResponse<CompanyResponse> listCompanies(Pageable pageable, UserPrincipal principal,
                                                        String search) {
        Role actorRole = UserPrincipal.getRole(principal);
        if (actorRole != Role.SYSTEM_ADMIN && actorRole != Role.AUDITOR) {
            auditLogService.logDenied(AuditEntity.COMPANY, "ALL", AuditAction.LIST,
                    UserPrincipal.getUsername(principal), UserPrincipal.getCompanyId(principal),
                    "Denied: role " + UserPrincipal.getRawRole(principal)
                            + " attempted to list all companies");
            throw new InvalidStateException("Access denied: Only SYSTEM_ADMIN or AUDITOR can view all companies");
        }

        Pageable byName = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(),
                Sort.by(Sort.Order.asc("name"), Sort.Order.asc("id")));
        Page<Company> page = companyRepository.search(STATUS_DELETED,
                SearchTerms.toLikePattern(search), byName);

        return PagedResponse.of(page, page.getContent().stream()
                .map(company -> mapToResponse(company, actorRole))
                .collect(Collectors.toList()));
    }

    // Логин могут занять до сохранения, поэтому проверку при сохранении не убирать.
    @Transactional(readOnly = true)
    public List<ProviderLoginOption> listFreeProviderLogins(UserPrincipal principal) {
        if (UserPrincipal.getRole(principal) != Role.SYSTEM_ADMIN) {
            auditLogService.logDenied(AuditEntity.COMPANY, "ALL", AuditAction.LIST,
                    UserPrincipal.getUsername(principal), UserPrincipal.getCompanyId(principal),
                    "Denied: role " + UserPrincipal.getRawRole(principal) + " attempted to list provider logins");
            throw new InvalidStateException("Access denied");
        }
        Set<String> taken = new HashSet<>(companyRepository.findAllProviderLogins());
        return providerLogins.eligibleLogins().stream()
                .map(login -> new ProviderLoginOption(MULTI_MERCHANT_PREFIX + login.login(), login.merchants()))
                .filter(option -> !taken.contains(option.login()))
                .toList();
    }

    @Transactional(readOnly = true)
    public CompanyResponse getCompany(String id, UserPrincipal principal) {
        Role actorRole = UserPrincipal.getRole(principal);
        String actorCompanyId = UserPrincipal.getCompanyId(principal);
        Company company = companyRepository.findById(id)
                .orElseThrow(() -> new BusinessException("Company not found"));

        if (STATUS_DELETED.equals(company.getStatus())) {
            throw new BusinessException("Company not found");
        }

        validateAccess(company.getId(), principal, actorRole, actorCompanyId);
        return mapToResponse(company, actorRole);
    }

    @Transactional
    public CompanyResponse updateCompany(String id, UpdateCompanyRequest request, UserPrincipal principal) {
        String actorUsername = UserPrincipal.getUsername(principal);
        Role actorRole = UserPrincipal.getRole(principal);
        if (actorRole != Role.SYSTEM_ADMIN) {
            auditLogService.logDenied(AuditEntity.COMPANY, id, AuditAction.UPDATE, actorUsername,
                    UserPrincipal.getCompanyId(principal),
                    "Denied: role " + UserPrincipal.getRawRole(principal)
                            + " attempted to update company " + id);
            throw new InvalidStateException("Access denied: Only SYSTEM_ADMIN can update companies");
        }

        Company company = companyRepository.findById(id)
                .orElseThrow(() -> new BusinessException("Company not found"));

        if (STATUS_DELETED.equals(company.getStatus())) {
            throw new BusinessException("Company not found");
        }

        // Правкой ставятся только эти два статуса: удаление идёт отдельно, со своей записью в журнале.
        if (request.status() != null && !request.status().isBlank()
                && !STATUS_ACTIVE.equals(request.status()) && !STATUS_INACTIVE.equals(request.status())) {
            throw new BusinessException("Company status must be ACTIVE or INACTIVE");
        }

        StringBuilder changes = new StringBuilder();
        String previousStatus = company.getStatus();
        if (request.name() != null && !request.name().isBlank() && !request.name().equals(company.getName())) {
            changes.append("Name changed from '").append(company.getName()).append("' to '").append(request.name()).append("'. ");
            company.setName(request.name());
        }
        if (request.status() != null && !request.status().isBlank() && !request.status().equals(previousStatus)) {
            changes.append("Status changed from '").append(company.getStatus()).append("' to '").append(request.status()).append("'. ");
            company.setStatus(request.status());
        }
        String providerLogin = request.providerLogin();
        if (providerLogin != null && !providerLogin.isBlank() && !providerLogin.equals(company.getProviderLogin())) {
            requireActiveMultiMerchantLogin(providerLogin);
            requireFreeProviderLogin(providerLogin, company.getId());
            requireLoginCoversTerminals(providerLogin, company);
            changes.append("Provider login changed from '").append(company.getProviderLogin()).append("' to '").append(providerLogin).append("'. ");
            company.setProviderLogin(providerLogin);
        }
        // Пустой VÖEN — не менять: стереть его правкой нельзя.
        if (request.taxId() != null && !request.taxId().isBlank() && !request.taxId().equals(company.getTaxId())) {
            changes.append("Tax ID changed from '").append(company.getTaxId()).append("' to '").append(request.taxId()).append("'. ");
            company.setTaxId(request.taxId());
        }
        // В журнал — только факт смены, сам пароль не писать.
        if (request.providerPassword() != null && !request.providerPassword().isBlank()) {
            changes.append("Provider password changed. ");
            company.setProviderPassword(credentialCipher.encrypt(request.providerPassword()));
        }

        // Если ничего не изменилось, не пишем ни журнал, ни updated_by.
        if (changes.isEmpty()) {
            return mapToResponse(company, actorRole);
        }

        company.setUpdatedBy(actorUsername);
        company = companyRepository.saveAndFlush(company);

        eventPublisher.publishEvent(AuditEvent.of(
                AuditEntity.COMPANY,
                company.getId(),
                AuditAction.UPDATE,
                actorUsername,
                company.getId(),
                changes.toString()
        ));

        // Смена статуса — отдельная запись BLOCK или UNBLOCK: блокировки ищут по действию, а не в тексте.
        if (request.status() != null && !request.status().isBlank()
                && !request.status().equals(previousStatus)) {
            boolean reactivated = STATUS_ACTIVE.equals(request.status());
            eventPublisher.publishEvent(AuditEvent.of(
                    AuditEntity.COMPANY,
                    company.getId(),
                    reactivated ? AuditAction.UNBLOCK : AuditAction.BLOCK,
                    actorUsername,
                    company.getId(),
                    (reactivated ? "Company reactivated" : "Company set to " + request.status())
                            + " (was " + previousStatus + ")"
            ));
        }

        return mapToResponse(company, actorRole);
    }

    @Transactional
    public void deleteCompany(String id, UserPrincipal principal) {
        String actorUsername = UserPrincipal.getUsername(principal);
        Role actorRole = UserPrincipal.getRole(principal);
        if (actorRole != Role.SYSTEM_ADMIN) {
            auditLogService.logDenied(AuditEntity.COMPANY, id, AuditAction.DELETE, actorUsername,
                    UserPrincipal.getCompanyId(principal),
                    "Denied: role " + UserPrincipal.getRawRole(principal)
                            + " attempted to delete company " + id);
            throw new InvalidStateException("Access denied: Only SYSTEM_ADMIN can delete companies");
        }

        Company company = companyRepository.findById(id)
                .orElseThrow(() -> new BusinessException("Company not found"));

        company.setStatus(STATUS_DELETED);
        company.setUpdatedBy(actorUsername);
        companyRepository.save(company);

        eventPublisher.publishEvent(AuditEvent.of(
                AuditEntity.COMPANY,
                company.getId(),
                AuditAction.DELETE,
                actorUsername,
                company.getId(),
                "Soft deleted company"
        ));
    }

    private void validateAccess(String targetCompanyId, UserPrincipal principal,
                                Role actorRole, String actorCompanyId) {
        if (actorRole == Role.SYSTEM_ADMIN || actorRole == Role.AUDITOR) {
            return;
        }
        // Незнакомой роли отказываем и в своей компании.
        if (actorRole != null && targetCompanyId != null && targetCompanyId.equals(actorCompanyId)) {
            return;
        }
        auditLogService.logDenied(AuditEntity.COMPANY, targetCompanyId, AuditAction.READ,
                UserPrincipal.getUsername(principal), actorCompanyId,
                "Denied: role " + UserPrincipal.getRawRole(principal) + " of company " + actorCompanyId
                        + " attempted to read company " + targetCompanyId);
        throw new InvalidStateException("Access denied");
    }

    // Логин уникален: иначе две компании ходили бы к провайдеру с одними данными.
    private void requireFreeProviderLogin(String providerLogin, String companyId) {
        boolean taken = companyId == null
                ? companyRepository.existsByProviderLogin(providerLogin)
                : companyRepository.existsByProviderLoginAndIdNot(providerLogin, companyId);
        if (taken) {
            throw new ConflictException("Provider login is already used by another company");
        }
    }

    // Только при заведении и смене логина: уже сохранённые логины не проверяются.
    private void requireActiveMultiMerchantLogin(String providerLogin) {
        if (!providerLogin.startsWith(MULTI_MERCHANT_PREFIX) || providerLogin.length() == MULTI_MERCHANT_PREFIX.length()) {
            throw new BusinessException("Provider login must be a multimerchant login: " + MULTI_MERCHANT_PREFIX + "<login>");
        }
        if (!providerLogins.synchronised()) {
            throw new BusinessException("The provider login list has not been synchronised yet; "
                    + "refresh the provider directory and try again");
        }
        String login = providerLogin.substring(MULTI_MERCHANT_PREFIX.length());
        List<ProviderLoginSnapshotRepository.LoginLink> links = providerLogins.linksOf(login);
        if (links.isEmpty()) {
            throw new BusinessException("Provider login " + providerLogin
                    + " is not in the synchronised list of multimerchant logins");
        }
        if (links.stream().noneMatch(link -> PROVIDER_ACTIVE.equals(link.loginStatus()))) {
            throw new BusinessException("Provider login " + providerLogin + " is not active at the provider");
        }
        if (links.stream().noneMatch(link -> PROVIDER_ACTIVE.equals(link.linkStatus()) && link.merchantRid() != null)) {
            throw new BusinessException("Provider login " + providerLogin + " has no active merchants at the provider");
        }
    }

    // Новый логин должен покрывать мерчантов всех терминалов, и заблокированных: иначе у них пропадут платежи,
    // возвраты и выписка.
    private void requireLoginCoversTerminals(String providerLogin, Company company) {
        Set<String> merchants = providerLogins.activeMerchantRidsOf(providerLogin.substring(MULTI_MERCHANT_PREFIX.length()));
        List<Integer> uncovered = terminalRepository.findAllByCompanyIdOrderByNameAscIdAsc(company.getId()).stream()
                .filter(terminal -> terminal.getMerchantRid() != null && !merchants.contains(terminal.getMerchantRid()))
                .map(Terminal::getId)
                .sorted()
                .toList();
        if (!uncovered.isEmpty()) {
            log.warn("Refusing provider login {} for company {}: it has no active link to the merchants of terminals {}",
                    providerLogin, company.getId(), uncovered);
            throw new BusinessException("Provider login " + providerLogin + " has no active link to the merchants of "
                    + "terminals " + uncovered.stream().map(String::valueOf).collect(Collectors.joining(", "))
                    + " of company " + company.getId() + "; link them to this login at the provider and refresh "
                    + "the provider directory, or move the terminals to another company first");
        }
    }

    // Логин к провайдеру видит только SYSTEM_ADMIN.
    private CompanyResponse mapToResponse(Company company, Role actorRole) {
        return new CompanyResponse(
                company.getId(),
                company.getName(),
                company.getStatus(),
                actorRole == Role.SYSTEM_ADMIN ? company.getProviderLogin() : null,
                company.getTaxId(),
                company.getCreatedBy(),
                company.getCreatedAt(),
                company.getUpdatedBy(),
                company.getUpdatedAt()
        );
    }
}
