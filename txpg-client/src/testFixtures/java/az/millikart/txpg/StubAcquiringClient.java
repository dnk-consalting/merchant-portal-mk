package az.millikart.txpg;

import az.millikart.txpg.dto.EcomCreateOrderResponse;
import az.millikart.txpg.dto.MoneyOperationResult;
import az.millikart.txpg.dto.NewOrder;
import az.millikart.txpg.dto.TerminalCheckResult;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// Всегда отвечает успехом. Держать только в testFixtures: в боевой сборке он отвечал бы «оплачено», не спросив
// эквайера.
public class StubAcquiringClient implements AcquiringClient {

    private static final Logger log = LoggerFactory.getLogger(StubAcquiringClient.class);

    @Override
    public EcomCreateOrderResponse createEcomOrder(NewOrder order, ProviderCredentials credentials, String terminalRid,
                                                   UUID ridByMerchant, String hppRedirectUrl) {
        long orderId = (long) (Math.random() * 1000000000L);
        // Без параметров: номер заказа и пароль добавляет сервис.
        String hppUrl = "https://gateway.txpg.example.com/pay";
        log.info("[STUB PROVIDER] createEcomOrder for ridByMerchant: {}, amount: {}, generated orderId: {}", ridByMerchant, order.amount(), orderId);
        return new EcomCreateOrderResponse(
                new EcomCreateOrderResponse.Order(hppUrl, orderId, "Preparing", "password123")
        );
    }

    @Override
    public MoneyOperationResult completeDms(String providerOrderId, ProviderCredentials credentials, BigDecimal amount) {
        log.info("[STUB PROVIDER] completeDms for providerOrderId: {}, amount: {}", providerOrderId, amount);
        return confirmedOperation();
    }

    @Override
    public MoneyOperationResult refund(String providerOrderId, ProviderCredentials credentials, BigDecimal amount) {
        log.info("[STUB PROVIDER] refund for providerOrderId: {}, amount: {}", providerOrderId, amount);
        return confirmedOperation();
    }

    @Override
    public Map<String, Object> getOrderStatus(String providerOrderId, String password, ProviderCredentials credentials) {
        log.info("[STUB PROVIDER] getOrderStatus for providerOrderId: {}", providerOrderId);
        Map<String, Object> response = new HashMap<>();
        response.put("status", "FullyPaid");
        response.put("id", providerOrderId);
        return response;
    }

    // Нужен другой исход — подмените клиента моком.
    @Override
    public TerminalCheckResult checkOrderCreation(ProviderCredentials credentials, String terminalRid) {
        log.info("[STUB PROVIDER] checkOrderCreation for login: {}", credentials.login());
        return TerminalCheckResult.ok();
    }

    // Ответ как у настоящего шлюза. Номера каждый раз разные, чтобы не совпали у двух частичных возвратов.
    private static MoneyOperationResult confirmedOperation() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyMMdd"));
        String approvalCode = String.format("%06d", random.nextInt(1_000_000));
        String tranActionId = stamp + "-" + String.format("%08d", random.nextInt(100_000_000)) + "-"
                + String.format("%06x", random.nextInt(0x1000000)) + "=";
        String ridByPmo = stamp + String.format("%012d", random.nextLong(1_000_000_000_000L));

        Map<String, Object> match = new HashMap<>();
        match.put("tranActionId", tranActionId);
        match.put("ridByPmo", ridByPmo);
        Map<String, Object> tran = new HashMap<>();
        tran.put("approvalCode", approvalCode);
        tran.put("match", match);
        Map<String, Object> raw = new HashMap<>();
        raw.put("tran", tran);
        return new MoneyOperationResult(approvalCode, tranActionId, ridByPmo, raw);
    }
}
