package az.millikart.txpg.dto;

import java.util.Map;

// ridByPmo есть всегда, approvalCode и tranActionId могут отсутствовать.
public record MoneyOperationResult(
        String approvalCode,
        String tranActionId,
        String ridByPmo,
        Map<String, Object> raw
) {
}
