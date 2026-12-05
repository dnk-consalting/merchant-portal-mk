package az.millikart.pbl.dto;

import java.math.BigDecimal;

// Публичный чек по закону о платёжных услугах (ст. 17.1) и правилам ЦБ АР № 12/3. IP, user agent, пароль заказа и
// первые цифры карты сюда не класть. Нет значения — нет строки.
public record PaymentReceiptView(
        String state,
        String providerName,
        String providerTaxId,
        String merchantName,
        String merchantTaxId,
        String terminalName,
        String terminalCode,
        // receiptNumber — номер заказа у провайдера; referenceNumber — RRN, по нему операцию находит банк.
        String receiptNumber,
        String referenceNumber,
        String approvalCode,
        String operationTime,
        String cardBrand,
        String cardLastFour,
        BigDecimal amount,
        String currency,
        String linkNumber,
        String merchantOrderId,
        String description,
        String customerName,
        String customerEmail,
        String customerPhone
) {
}
