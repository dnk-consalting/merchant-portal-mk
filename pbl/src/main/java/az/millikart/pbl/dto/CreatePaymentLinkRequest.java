package az.millikart.pbl.dto;

import az.millikart.pbl.domain.PaymentType;
import az.millikart.pbl.domain.UsageType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

// Длины — по ширине колонок: длиннее база не примет.
// Это же тело принимает внешний API: новое поле здесь меняет и контракт мерчантов.
public record CreatePaymentLinkRequest(

        @Size(max = 255, message = "merchantOrderId must be at most 255 characters")
        String merchantOrderId,

        @NotNull(message = "terminal is required")
        Integer terminal,

        @NotNull(message = "amount is required")
        @Positive(message = "amount must be positive")
        @DecimalMin(value = "0.0", inclusive = false, message = "amount must be positive")
        // База молча округлит третий знак, и сумма в ответе разойдётся с суммой у эквайера.
        @Digits(integer = 17, fraction = 2, message = "amount must have at most 17 integer digits and 2 decimal places")
        BigDecimal amount,

        @NotBlank(message = "currency is required")
        @Size(min = 3, max = 3, message = "currency must be a 3-letter ISO 4217 code")
        String currency,

        @Size(max = 255, message = "description must be at most 255 characters")
        String description,

        @Valid
        CustomerDto customer,

        @NotNull(message = "paymentType is required")
        PaymentType paymentType,

        @NotNull(message = "usageType is required")
        UsageType usageType,

        @Positive(message = "maxPayments must be greater than 0")
        Integer maxPayments,

        // Пусто — срок по умолчанию. @Future не ставить: обе границы проверяет сервис с понятным текстом отказа.
        Instant expiresAt,

        Map<String, Object> metadata
) {

    @AssertTrue(message = "maxPayments is required and must be greater than 0 when usageType is MULTIPLE")
    public boolean isMaxPaymentsValid() {
        if (usageType == UsageType.MULTIPLE) {
            return maxPayments != null && maxPayments > 0;
        }
        return true;
    }
}
