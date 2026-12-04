package az.millikart.directory.controller;

import az.millikart.common.dto.PagedResponse;
import az.millikart.common.search.SearchTerms;
import az.millikart.common.security.UserPrincipal;
import az.millikart.directory.dto.CompanyResponse;
import az.millikart.directory.dto.CreateCompanyRequest;
import az.millikart.directory.dto.ProviderLoginOption;
import az.millikart.directory.dto.UpdateCompanyRequest;
import az.millikart.directory.service.CompanyService;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/companies")
public class CompanyController {

    private final CompanyService companyService;

    public CompanyController(CompanyService companyService) {
        this.companyService = companyService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public CompanyResponse create(@Valid @RequestBody CreateCompanyRequest request,
                                  @AuthenticationPrincipal UserPrincipal principal) {
        return companyService.createCompany(request, principal);
    }

    private static final int MAX_PAGE_SIZE = 200;

    // Неверные page и size исправляем, а не отвергаем: иначе PageRequest.of упадёт и клиент получит 500.
    @GetMapping
    public PagedResponse<CompanyResponse> list(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String search,
            @AuthenticationPrincipal UserPrincipal principal) {
        Pageable pageable = PageRequest.of(
                Math.max(page, 0),
                Math.clamp(size, 1, MAX_PAGE_SIZE));
        return companyService.listCompanies(pageable, principal, SearchTerms.normalize(search));
    }

    // Этот путь сильнее /{id}: компанию с кодом provider-logins через GET /{id} не прочесть.
    @GetMapping("/provider-logins")
    public List<ProviderLoginOption> providerLogins(@AuthenticationPrincipal UserPrincipal principal) {
        return companyService.listFreeProviderLogins(principal);
    }

    @GetMapping("/{id}")
    public CompanyResponse get(@PathVariable String id,
                               @AuthenticationPrincipal UserPrincipal principal) {
        return companyService.getCompany(id, principal);
    }

    @PatchMapping("/{id}")
    public CompanyResponse update(@PathVariable String id,
                                  @Valid @RequestBody UpdateCompanyRequest request,
                                  @AuthenticationPrincipal UserPrincipal principal) {
        return companyService.updateCompany(id, request, principal);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String id,
                       @AuthenticationPrincipal UserPrincipal principal) {
        companyService.deleteCompany(id, principal);
    }
}
