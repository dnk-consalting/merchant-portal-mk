package az.millikart.ecom.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

// Сводка по выписке провайдера, а не по ссылкам портала. Суммы — по валютам, общего итога нет.
public record EcomDashboardResponse(
        Window window,
        List<CurrencyTotals> totals,
        // Все статусы по порядку, нулевые тоже.
        Map<String, Long> statusCounts,
        // Каждый день периода для каждой валюты, пустые — с нулями.
        List<DailyTotal> dailyTotals,
        // Пять терминалов с наибольшей выручкой в каждой валюте.
        List<TerminalTotal> topTerminals
) {

    public record Window(Instant from, Instant to, String zone) {
    }

    // paidCount — заказы со списанием, даже если их потом вернули; среднее считается по ним. netAmount — списанное
    // минус возвраты.
    public record CurrencyTotals(String currency, long orderCount, long paidCount, BigDecimal capturedAmount,
                                 BigDecimal refundedAmount, BigDecimal netAmount, BigDecimal averagePaidAmount) {
    }

    public record DailyTotal(LocalDate date, String currency, BigDecimal netAmount, long orderCount) {
    }

    // Если терминала нет в слепке, логин и номер пусты, а название берётся из выписки.
    public record TerminalTotal(String currency, String merchantRid, String login, String terminalRid, String title,
                                BigDecimal netAmount, long orderCount) {
    }
}
