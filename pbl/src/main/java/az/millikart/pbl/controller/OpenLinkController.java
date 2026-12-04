package az.millikart.pbl.controller;

import az.millikart.common.web.ClientIp;
import az.millikart.common.web.TrustedProxies;
import az.millikart.pbl.dto.PaymentPageView;
import az.millikart.pbl.dto.PaymentReceiptView;
import az.millikart.txpg.ProviderPayloads;
import az.millikart.pbl.service.OpenLinkService;
import az.millikart.pbl.service.PaymentLinkService;
import java.net.URI;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

@Controller
@RequestMapping("/api/v1/payment-links")
public class OpenLinkController {

    private static final Logger log = LoggerFactory.getLogger(OpenLinkController.class);

    private final OpenLinkService openLinkService;
    private final PaymentLinkService paymentLinkService;
    private final TrustedProxies trustedProxies;

    public OpenLinkController(OpenLinkService openLinkService,
                              PaymentLinkService paymentLinkService,
                              TrustedProxies trustedProxies) {
        this.openLinkService = openLinkService;
        this.paymentLinkService = paymentLinkService;
        this.trustedProxies = trustedProxies;
    }

    // GET ничего не создаёт: его шлют боты мессенджеров, заказ заводит только POST. Ответ не выдаёт, существует ли
    // ссылка.
    @GetMapping("/{id}/open")
    public String paymentPage(@PathVariable UUID id, Model model, HttpServletResponse response) {
        Optional<PaymentPageView> page = openLinkService.paymentPage(id);
        if (page.isEmpty()) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
        }
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        model.addAttribute("page", page.orElse(null));
        return "pay";
    }

    // 303, чтобы после POST браузер открыл страницу оплаты через GET.
    @PostMapping("/{id}/open")
    public ResponseEntity<Void> open(@PathVariable UUID id, HttpServletRequest request) {
        // Адрес брать только через ClientIp: иначе плательщик его подделает.
        String clientIp = ClientIp.resolve(request, trustedProxies.addresses());
        String userAgent = request.getHeader("User-Agent");
        String redirectUrl = openLinkService.openAndBuildRedirect(id, clientIp, userAgent);
        // В адресе пароль заказа: в лог — только через urlForLog.
        log.debug("Redirecting the payer to {}", ProviderPayloads.urlForLog(redirectUrl));
        return ResponseEntity.status(HttpStatus.SEE_OTHER)
                .location(URI.create(redirectUrl))
                .build();
    }

    // Параметры ID, PASSWORD и STATUS не читать и в лог не писать: их может подделать кто угодно.
    @GetMapping("/redirect/{tx}")
    public String redirectPage(@PathVariable("tx") String tx, Model model) {
        PaymentReceiptView receipt = null;
        try {
            UUID ridByMerchant = UUID.fromString(tx);
            try {
                receipt = paymentLinkService.refreshByRidByMerchant(ridByMerchant).orElse(null);
            } catch (OptimisticLockingFailureException e) {
                // Ссылку одновременно изменил другой запрос: повторяем один раз.
                log.info("Return page refresh for a payment raced with another update of its link; retrying once");
                receipt = paymentLinkService.refreshByRidByMerchant(ridByMerchant).orElse(null);
            }
        } catch (IllegalArgumentException e) {
            log.warn("Payment return page requested with a malformed transaction reference");
        }

        // null — «сведения недоступны»: нельзя выдать, есть ли такая операция.
        model.addAttribute("receipt", receipt);
        return "redirect";
    }
}
