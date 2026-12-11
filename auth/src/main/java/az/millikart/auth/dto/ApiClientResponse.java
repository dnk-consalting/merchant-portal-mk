package az.millikart.auth.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

// Секрета и его хэша здесь нет и быть не должно.
public record ApiClientResponse(
        UUID id,
        String clientId,
        String name,
        String companyId,
        String status,
        boolean dmsLinksAllowed,
        // По возрастанию номера.
        List<Integer> terminalIds,
        String createdBy,
        Instant createdAt,
        Instant secretChangedAt,
        Instant revokedAt
) {
}
