package az.millikart.ecom.dto;

import java.math.BigDecimal;

// Подтверждённая операция. acquirerReference есть всегда, refundId и approvalCode бывают пустыми.
public record EcomMoneyOperationResponse(
        String orderId,
        // REFUND или CAPTURE
        String kind,
        BigDecimal amount,
        String refundId,
        String acquirerReference,
        String approvalCode
) {
}
