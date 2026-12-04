package az.millikart.txpg.dto;

import java.math.BigDecimal;

// payer — клиент для 3DS, может быть null.
public record NewOrder(
        boolean dms,
        BigDecimal amount,
        String currency,
        String description,
        EcomCreateOrderRequest.TdsPresetAreq payer
) {
}
