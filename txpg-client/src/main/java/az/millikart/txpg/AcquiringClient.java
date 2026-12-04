package az.millikart.txpg;

import az.millikart.txpg.dto.EcomCreateOrderResponse;
import az.millikart.txpg.dto.MoneyOperationResult;
import az.millikart.txpg.dto.NewOrder;
import az.millikart.txpg.dto.TerminalCheckResult;
import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

public interface AcquiringClient {
    // Логин и пароль — компании, а не терминала.
    EcomCreateOrderResponse createEcomOrder(NewOrder order, ProviderCredentials credentials, String terminalRid,
                                            UUID ridByMerchant, String hppRedirectUrl);

    // Нет подтверждения (ridByPmo) — бросают PaymentOutcomeUnknownException: исход неизвестен.
    MoneyOperationResult completeDms(String providerOrderId, ProviderCredentials credentials, BigDecimal amount);

    MoneyOperationResult refund(String providerOrderId, ProviderCredentials credentials, BigDecimal amount);

    Map<String, Object> getOrderStatus(String providerOrderId, String password, ProviderCredentials credentials);

    // Создаёт пробный заказ. Никогда не бросает: любой исход показывают администратору.
    TerminalCheckResult checkOrderCreation(ProviderCredentials credentials, String terminalRid);
}
