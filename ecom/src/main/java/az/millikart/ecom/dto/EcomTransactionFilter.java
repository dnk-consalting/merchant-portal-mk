package az.millikart.ecom.dto;

import az.millikart.ecom.service.EcomPaymentType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

// merchantRids задаёт сервис по правам пользователя, пустым он сюда не приходит.
public record EcomTransactionFilter(
        List<String> merchantRids,
        // Период по дате создания заказа, dateTo не входит.
        Instant dateFrom,
        Instant dateTo,
        BigDecimal minAmount,
        BigDecimal maxAmount,
        // Номер заказа, ridByMerchant или RRN, только точное совпадение.
        String query,
        // null — без фильтра. Статуса здесь нет: он считается в Java после сборки заказа.
        EcomPaymentType paymentType
) {
}
