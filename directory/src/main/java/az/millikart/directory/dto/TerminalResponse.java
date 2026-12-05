package az.millikart.directory.dto;

import az.millikart.directory.domain.TerminalStatus;
import java.time.Instant;

public record TerminalResponse(
        Integer id,
        String name,
        String login,
        // Номер терминала у провайдера, виден на экранах. Если пусто, терминал подписан логином.
        String terminalRid,
        // Терминал из справочника провайдера: название оттуда, правкой не меняется.
        boolean providerLinked,
        String companyId,
        TerminalStatus status,
        // Разрешены ли DMS-ссылки.
        boolean dmsAllowed,
        String createdBy,
        Instant createdAt,
        String updatedBy,
        Instant updatedAt
) {
}
