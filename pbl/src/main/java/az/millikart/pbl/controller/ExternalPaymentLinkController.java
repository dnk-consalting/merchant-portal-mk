package az.millikart.pbl.controller;

import az.millikart.common.dto.PagedResponse;
import az.millikart.common.security.UserPrincipal;
import az.millikart.pbl.domain.PaymentLinkStatus;
import az.millikart.pbl.domain.TransactionStatus;
import az.millikart.pbl.dto.CreatePaymentLinkRequest;
import az.millikart.pbl.dto.ExternalLinkResponse;
import az.millikart.pbl.dto.ExternalPaymentResponse;
import az.millikart.pbl.service.ExternalLinkService;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

// Внешний API для программ мерчантов. Сюда проходит только токен клиента: границу держит ExternalApi в common.
// Адреса и поля — контракт мерчантов: менять только добавлением.
@RestController
@RequestMapping("/api/ext/v1")
public class ExternalPaymentLinkController {

    static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";
    static final String REPLAYED_HEADER = "Idempotent-Replayed";

    // Общий потолок страницы всех списков проекта.
    private static final int MAX_PAGE_SIZE = 200;

    private final ExternalLinkService externalLinks;

    public ExternalPaymentLinkController(ExternalLinkService externalLinks) {
        this.externalLinks = externalLinks;
    }

    // Заголовок необязателен для Spring, чтобы отказ о нём шёл с кодом, а не общим текстом о параметре.
    @PostMapping("/payment-links")
    public ResponseEntity<ExternalLinkResponse> create(
            @RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
            @Valid @RequestBody CreatePaymentLinkRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {
        ExternalLinkService.Created created = externalLinks.create(idempotencyKey, request, principal);
        // Повтор отвечает тем же 201: клиенту, написанному под первый ответ, не нужна вторая ветка.
        ResponseEntity.BodyBuilder response = ResponseEntity.status(HttpStatus.CREATED);
        if (created.replayed()) {
            response.header(REPLAYED_HEADER, "true");
        }
        return response.body(created.link());
    }

    @GetMapping("/payment-links/{id}")
    public ExternalLinkResponse get(@PathVariable UUID id, @AuthenticationPrincipal UserPrincipal principal) {
        return externalLinks.get(id, principal);
    }

    @GetMapping("/payment-links")
    public PagedResponse<ExternalLinkResponse> list(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) Integer terminal,
            @RequestParam(required = false) PaymentLinkStatus status,
            @RequestParam(required = false) String merchantOrderId,
            @AuthenticationPrincipal UserPrincipal principal) {
        String orderId = merchantOrderId == null || merchantOrderId.isEmpty() ? null : merchantOrderId;
        return externalLinks.list(terminal, status, orderId, newestFirst(page, size), principal);
    }

    @PostMapping("/payment-links/{id}/cancel")
    public ExternalLinkResponse cancel(@PathVariable UUID id, @AuthenticationPrincipal UserPrincipal principal) {
        return externalLinks.cancel(id, principal);
    }

    @GetMapping("/payment-links/{id}/payments")
    public PagedResponse<ExternalPaymentResponse> payments(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) TransactionStatus status,
            @AuthenticationPrincipal UserPrincipal principal) {
        return externalLinks.payments(id, status, newestFirst(page, size), principal);
    }

    // POST, а не GET: опрос меняет состояние оплаты и ссылки.
    @PostMapping("/payments/{id}/refresh")
    public ExternalPaymentResponse refresh(@PathVariable UUID id, @AuthenticationPrincipal UserPrincipal principal) {
        return externalLinks.refresh(id, principal);
    }

    // Сортировка заканчивается на id, иначе строка попадёт на две страницы. Неверные page и size исправляем.
    private static Pageable newestFirst(int page, int size) {
        return PageRequest.of(Math.max(page, 0), Math.clamp(size, 1, MAX_PAGE_SIZE),
                Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id")));
    }
}
