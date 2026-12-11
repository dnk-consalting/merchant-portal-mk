package az.millikart.auth.controller;

import az.millikart.auth.dto.ApiClientResponse;
import az.millikart.auth.dto.ApiClientSecretResponse;
import az.millikart.auth.dto.CreateApiClientRequest;
import az.millikart.auth.dto.UpdateApiClientRequest;
import az.millikart.auth.service.ApiClientService;
import az.millikart.common.dto.PagedResponse;
import az.millikart.common.security.UserPrincipal;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

// Клиенты внешнего API. Права проверяет сервис: только SYSTEM_ADMIN.
@RestController
@RequestMapping("/api/v1/api-clients")
public class ApiClientController {

    // Общий потолок страницы всех списков проекта.
    private static final int MAX_PAGE_SIZE = 200;

    private final ApiClientService apiClientService;

    public ApiClientController(ApiClientService apiClientService) {
        this.apiClientService = apiClientService;
    }

    // Секрет есть только в этом ответе и в ответе его замены.
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiClientSecretResponse create(@Valid @RequestBody CreateApiClientRequest request,
                                          @AuthenticationPrincipal UserPrincipal principal) {
        return apiClientService.create(request, principal);
    }

    // Неверные page и size исправляем, а не отвергаем.
    @GetMapping
    public PagedResponse<ApiClientResponse> list(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String companyId,
            @AuthenticationPrincipal UserPrincipal principal) {
        String company = companyId == null || companyId.isBlank() ? null : companyId.trim();
        return apiClientService.list(
                PageRequest.of(Math.max(page, 0), Math.clamp(size, 1, MAX_PAGE_SIZE)), company, principal);
    }

    @GetMapping("/{id}")
    public ApiClientResponse get(@PathVariable UUID id, @AuthenticationPrincipal UserPrincipal principal) {
        return apiClientService.get(id, principal);
    }

    @PatchMapping("/{id}")
    public ApiClientResponse update(@PathVariable UUID id,
                                    @Valid @RequestBody UpdateApiClientRequest request,
                                    @AuthenticationPrincipal UserPrincipal principal) {
        return apiClientService.update(id, request, principal);
    }

    @PostMapping("/{id}/secret")
    public ApiClientSecretResponse replaceSecret(@PathVariable UUID id,
                                                 @AuthenticationPrincipal UserPrincipal principal) {
        return apiClientService.replaceSecret(id, principal);
    }

    @PostMapping("/{id}/revoke")
    public ApiClientResponse revoke(@PathVariable UUID id, @AuthenticationPrincipal UserPrincipal principal) {
        return apiClientService.revoke(id, principal);
    }
}
