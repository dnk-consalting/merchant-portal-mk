package az.millikart.ecom.dto;

import java.math.BigDecimal;
import java.time.Instant;

// Коды провайдера отдаём рядом с нашим разбором, чтобы ошибку разбора было видно.
public record EcomOperationResponse(
        // Только строкой: 18 цифр в double теряют точность.
        String tranId,
        Instant at,
        // Значения — из EcomOperationKind.
        String kind,
        String type,
        String phase,
        String voidKind,
        String authKind,
        String resultCode,
        BigDecimal amount,
        // Сколько списано: у холда и его отмены 0, у возврата и отмены покупки — с минусом.
        BigDecimal clearAmount,
        String currency,
        String rrn
) {
}
