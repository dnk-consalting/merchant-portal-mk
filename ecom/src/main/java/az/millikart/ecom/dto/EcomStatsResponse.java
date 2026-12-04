package az.millikart.ecom.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

// Итоги по всем заказам периода, а не по странице. Разные валюты не складывать.
public record EcomStatsResponse(
        long orderCount,
        // Все статусы по порядку, нулевые тоже.
        Map<String, Long> statusCounts,
        List<CurrencyTotal> totals
) {

    public record CurrencyTotal(String currency, BigDecimal capturedAmount, BigDecimal refundedAmount) {
    }
}
