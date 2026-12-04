package az.millikart.pbl.dto;

import java.math.BigDecimal;
import java.util.UUID;

// Все три номера — от эквайера.
public record RefundResponse(
        UUID transactionId,
        // Статус после этого возврата.
        String status,
        BigDecimal amount,
        // Номер возврата у провайдера, может отсутствовать.
        String refundId,
        // Номер возврата в процессинге; без него возврат не подтверждён.
        String acquirerReference,
        // Может отсутствовать.
        String approvalCode
) {
}
