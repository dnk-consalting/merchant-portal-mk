package az.millikart.auth.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record UserResponse(
        UUID id,
        String username,
        String fullName,
        String role,
        String companyId,
        String status,
        Instant createdAt,
        // Пароль задал не владелец, и его ещё не сменили.
        boolean passwordChangeRequired,
        // У ролей вне компании всегда true.
        boolean dmsLinksAllowed,
        // true только после первого верного кода.
        boolean mfaEnabled,
        // Терминалы сотрудника по возрастанию номера; у других ролей пусто.
        List<Integer> terminalIds
) {
}
