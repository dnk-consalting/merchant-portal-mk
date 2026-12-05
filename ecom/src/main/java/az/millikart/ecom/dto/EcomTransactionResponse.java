package az.millikart.ecom.dto;

import az.millikart.common.money.OperationActions;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

// Строка — заказ, а не операция: у DMS-платежа операций минимум две, и он бы задвоился.
public record EcomTransactionResponse(
        String orderId,
        // Номер мерчанта у провайдера.
        String merchantRid,
        String merchantTitle,
        // Номер платежа у мерчанта. Бывает пустым, ничем не подменять.
        String ridByMerchant,
        // Наш статус; коды провайдера — рядом.
        String status,
        String providerStatus,
        String providerPrevStatus,
        // Сумма заказа. Списанное — в capturedAmount, оно может отличаться.
        BigDecimal amount,
        BigDecimal capturedAmount,
        BigDecimal refundedAmount,
        String currency,
        String description,
        Instant createdAt,
        Instant lastOperationAt,
        String cardMask,
        String rrn,
        // Код ответа по последней операции, только если одобренных не было.
        String declineCode,
        List<EcomOperationResponse> operations,
        // Только в карточке заказа, в списке null.
        OperationActions actions,
        // Операция портала, если заказ завёл он. Тогда возврат и списание идут через pbl.
        String portalTransactionId
) {

    public EcomTransactionResponse withActions(OperationActions actions, String portalTransactionId) {
        return new EcomTransactionResponse(orderId, merchantRid, merchantTitle, ridByMerchant, status, providerStatus,
                providerPrevStatus, amount, capturedAmount, refundedAmount, currency, description, createdAt,
                lastOperationAt, cardMask, rrn, declineCode, operations, actions, portalTransactionId);
    }
}
