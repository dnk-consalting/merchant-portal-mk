package az.millikart.ecom.service;

import az.millikart.common.audit.AuditAction;
import az.millikart.common.audit.AuditEntity;
import az.millikart.common.audit.AuditLogService;
import az.millikart.common.exception.InvalidStateException;
import az.millikart.common.security.Role;
import az.millikart.common.security.UserPrincipal;
import az.millikart.ecom.repository.CompanyLoginRepository;
import az.millikart.ecom.repository.EmployeeMerchantRepository;
import az.millikart.ecom.repository.ProviderLoginRepository;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// Нет мерчантов — пустая выписка. «Нет мерчантов — показать всё» делать нельзя: компания увидит чужие обороты.
@Service
public class EcomScopeService {

    // В нашей базе логин компании с этим префиксом, в слепке — без него.
    static final String MULTI_MERCHANT_PREFIX = "MultiMerchantSys/";

    private final CompanyLoginRepository companies;
    private final ProviderLoginRepository providerLogins;
    private final AuditLogService auditLogService;
    private final EmployeeMerchantRepository employeeMerchants;

    public EcomScopeService(CompanyLoginRepository companies, ProviderLoginRepository providerLogins,
                            AuditLogService auditLogService, EmployeeMerchantRepository employeeMerchants) {
        this.companies = companies;
        this.providerLogins = providerLogins;
        this.auditLogService = auditLogService;
        this.employeeMerchants = employeeMerchants;
    }

    @Transactional(readOnly = true)
    public EcomScope scopeFor(UserPrincipal principal) {
        Role role = UserPrincipal.getRole(principal);
        // Клиент внешнего API работает только со своими ссылками: с компанией в токене он получил бы всю её выписку.
        if (role == null || role == Role.API_CLIENT) {
            auditLogService.logDenied(AuditEntity.TERMINAL, "ALL", AuditAction.LIST,
                    UserPrincipal.getUsername(principal), UserPrincipal.getCompanyId(principal),
                    "Denied: " + (role == null ? "unrecognised role " + UserPrincipal.getRawRole(principal) : "role " + role)
                            + " asked for acquiring transactions");
            throw new InvalidStateException("Access denied");
        }

        // SYSTEM_ADMIN и AUDITOR видят мерчантов всех наших компаний, но не остальных мерчантов провайдера.
        if (role == Role.SYSTEM_ADMIN || role == Role.AUDITOR) {
            return scopeOf(companies.allProviderLogins());
        }

        String companyId = UserPrincipal.getCompanyId(principal);
        if (companyId == null) {
            auditLogService.logDenied(AuditEntity.TERMINAL, "ALL", AuditAction.LIST,
                    UserPrincipal.getUsername(principal), null,
                    "Denied: " + role + " without a company asked for acquiring transactions");
            throw new InvalidStateException("Access denied: User not assigned to a company");
        }
        if (role == Role.COMPANY_EMPLOYEE) {
            // Пересечение, а не замена: назначенный терминал не открывает сотруднику мерчанта, которого нет у
            // компании.
            List<String> assigned = employeeMerchants.assignedMerchantRids(UserPrincipal.getUserId(principal), companyId);
            if (assigned.isEmpty()) {
                return new EcomScope(List.of());
            }
            return new EcomScope(scopeOf(companies.providerLoginOf(companyId)).merchantRids().stream()
                    .filter(assigned::contains)
                    .toList());
        }
        return scopeOf(companies.providerLoginOf(companyId));
    }

    private EcomScope scopeOf(List<String> companyLogins) {
        List<String> logins = companyLogins.stream()
                .map(EcomScopeService::snapshotLogin)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        return new EcomScope(logins.isEmpty() ? List.of() : providerLogins.findLinkedMerchantRids(logins));
    }

    // У логина без префикса мерчантов в слепке нет.
    static String snapshotLogin(String login) {
        if (login == null || !login.startsWith(MULTI_MERCHANT_PREFIX)) {
            return null;
        }
        String value = login.substring(MULTI_MERCHANT_PREFIX.length());
        return value.isBlank() ? null : value;
    }
}
