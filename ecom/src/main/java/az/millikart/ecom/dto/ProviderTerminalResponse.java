package az.millikart.ecom.dto;

import java.time.Instant;

// Пароля нет: к провайдеру ходят с логином и паролем компании.
public record ProviderTerminalResponse(
        String rid,
        String title,
        String login,
        // Номер терминала у провайдера, виден на экранах.
        String terminalRid,
        boolean active,
        // Когда терминал последний раз был в выгрузке; null — ни разу.
        Instant lastSeenAt
) {
}
