package az.millikart.pbl.dto;

import az.millikart.common.money.OperationActions;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record TransactionResponse(
        UUID id,
        UUID paymentLinkId,
        String status,
        BigDecimal amount,
        // Списано по DMS, это потолок возвратов. null у SMS и у несписанных холдов.
        BigDecimal capturedAmount,
        BigDecimal refundedAmount,
        String currency,
        String description,
        String merchantOrderId,
        String paymentType,
        Integer terminalId,
        // Номер платежа. Не путать с merchantRid — мерчантом у провайдера.
        String ridByMerchant,
        String cardNumberMasked,
        String rrn,
        String approvalCode,
        Instant createdAt,
        String customerName,
        String customerEmail,
        String customerPhone,
        String clientIp,
        String userAgent,
        String providerOrderId,
        // Только записанные события, по порядку времени.
        List<TransactionEvent> statusHistory,
        // Причина отказа от эквайера, только у FAILED.
        String failureReason,
        // Только у одной операции, в списках null.
        OperationActions actions
) {

    // status — после события. amount и acquirerReference есть только у списания и возврата.
    public record TransactionEvent(
            Instant at,
            // STATUS — смена статуса, о действии которой записи нет.
            String type,
            String status,
            BigDecimal amount,
            String acquirerReference
    ) {
    }
}
