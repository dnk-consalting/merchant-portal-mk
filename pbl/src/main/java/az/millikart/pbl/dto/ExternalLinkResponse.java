package az.millikart.pbl.dto;

import az.millikart.pbl.domain.PaymentLinkStatus;
import az.millikart.pbl.domain.PaymentType;
import az.millikart.pbl.domain.UsageType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

// Ссылка во внешнем API. Пустые поля отдаются как null, а не пропускаются: у программы схема ответа одна. Новое
// поле — изменение контракта мерчантов; rid и счётчика возвратов здесь нет намеренно.
public record ExternalLinkResponse(
        UUID id,
        String merchantOrderId,
        Integer terminal,
        BigDecimal amount,
        String currency,
        String description,
        CustomerDto customer,
        PaymentType paymentType,
        UsageType usageType,
        Integer maxPayments,
        Integer currentPaymentsCount,
        PaymentLinkStatus status,
        String link,
        Map<String, Object> metadata,
        Instant expiresAt,
        Instant lastPaidAt,
        Instant createdAt
) {

    public static ExternalLinkResponse of(PaymentLinkResponse link) {
        return new ExternalLinkResponse(
                link.id(),
                link.merchantOrderId(),
                link.terminal(),
                link.amount(),
                link.currency(),
                link.description(),
                link.customer(),
                link.paymentType(),
                link.usageType(),
                link.maxPayments(),
                link.currentPaymentsCount(),
                link.status(),
                link.link(),
                link.metadata(),
                link.expiresAt(),
                link.lastPaidAt(),
                link.createdAt());
    }
}
