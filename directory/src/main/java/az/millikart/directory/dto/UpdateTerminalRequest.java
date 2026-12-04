package az.millikart.directory.dto;

import az.millikart.directory.domain.TerminalStatus;
import jakarta.validation.constraints.Size;

// Логина нет: его меняет только сверка со справочником. Смена status меняет и платёжные ссылки терминала.
public record UpdateTerminalRequest(
        @Size(max = 255, message = "Terminal name must be at most 255 characters")
        String name,
        String companyId,
        TerminalStatus status,
        // Разрешены ли DMS-ссылки; меняет только SYSTEM_ADMIN.
        Boolean dmsAllowed
) {
}
