package az.millikart.ecom.repository;

import java.math.BigDecimal;
import java.time.Instant;

// Заказ и одна его операция. Колонки — только те, что есть в запросе провайдера.
public record TxpgStatementRow(
        String orderId,
        String ridByMerchant,
        String orderStatus,
        String orderPrevStatus,
        String description,
        BigDecimal orderAmount,
        String orderCurrency,
        Instant orderCreatedAt,
        String merchantRid,
        String merchantTitle,
        String cardMask,
        // Только строкой: 18 цифр в double теряют точность.
        String tranId,
        String rrn,
        Instant tranAt,
        String resultCode,
        BigDecimal tranAmount,
        BigDecimal clearAmount,
        String tranCurrency,
        String tranType,
        String phase,
        String voidKind,
        String authKind
) {
}
