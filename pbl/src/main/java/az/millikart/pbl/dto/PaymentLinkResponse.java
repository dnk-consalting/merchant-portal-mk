package az.millikart.pbl.dto;

import az.millikart.pbl.domain.PaymentLinkStatus;
import az.millikart.pbl.domain.PaymentType;
import az.millikart.pbl.domain.UsageType;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record PaymentLinkResponse(
        UUID id,
        String rid,
        String merchantOrderId,
        Integer terminal,
        BigDecimal amount,
        String currency,
        String description,
        CustomerDto customer,
        PaymentType paymentType,
        UsageType usageType,
        Integer maxPayments,
        // Возврат число не снижает. Имя — часть API, не менять.
        Integer currentPaymentsCount,
        // В список ссылок не добавлять: будет запрос на каждую строку.
        Integer refundedPaymentsCount,
        PaymentLinkStatus status,
        String link,
        Map<String, Object> metadata,
        // null только у старых ссылок: они не истекают.
        Instant expiresAt,
        // Последняя оплата; после возврата не исчезает. null — оплат не было.
        Instant lastPaidAt,
        Instant createdAt
) {
}
