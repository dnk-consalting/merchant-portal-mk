package az.millikart.pbl.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

// Суммы разных валют не складывать.
public record DashboardSummaryResponse(
        Window window,
        List<CurrencyTotals> totals,
        List<StatusCount> statusBreakdown,
        List<DailyTotal> dailyTotals,
        List<HourlyCount> hourlyTotals,
        List<TerminalTotal> topTerminals,
        PaymentLinkTotals paymentLinks,
        LinkFunnel linkFunnel,
        TimeToPay timeToPay
) {

    // zone — пояс, в котором сервер считал сутки и часы.
    public record Window(Instant from, Instant to, String zone) {
    }

    // Возвращённые платежи тоже здесь: возврат вычитается отдельно.
    public record CurrencyTotals(
            String currency,
            long transactionCount,
            long paidCount,
            long failedCount,
            long pendingCount,
            long refundedCount,
            BigDecimal paidAmount,
            BigDecimal refundedAmount,
            BigDecimal netAmount,
            BigDecimal averagePaidAmount
    ) {
    }

    // Все статусы, включая нулевые.
    public record StatusCount(String status, long count) {
    }

    public record DailyTotal(LocalDate date, String currency, BigDecimal netAmount, long transactionCount) {
    }

    public record HourlyCount(int hour, long transactionCount) {
    }

    // Терминала уже нет — его поля null, подпись не выдумывать.
    public record TerminalTotal(
            String currency,
            Integer terminalId,
            String terminalRid,
            String terminalLogin,
            String terminalName,
            BigDecimal netAmount,
            long transactionCount
    ) {
    }

    public record PaymentLinkTotals(
            long total,
            List<PaymentTypeCount> byPaymentType,
            List<UsageTypeCount> byUsageType,
            List<LinkStatusCount> byStatus
    ) {
    }

    public record PaymentTypeCount(String paymentType, long count) {
    }

    public record UsageTypeCount(String usageType, long count) {
    }

    public record LinkStatusCount(String status, long count) {
    }

    // Ссылки, созданные в периоде; их попытки считаются и после него. Холд — тоже оплата.
    public record LinkFunnel(long created, long opened, long paymentStarted, long paid) {
    }

    // Только одноразовые ссылки. Оплат нет — medianSeconds null, а не ноль.
    public record TimeToPay(long paidLinks, Long medianSeconds, List<TimeToPayBucket> buckets) {
    }

    // Все четыре интервала по порядку, включая нулевые.
    public record TimeToPayBucket(String range, long count) {
    }
}
