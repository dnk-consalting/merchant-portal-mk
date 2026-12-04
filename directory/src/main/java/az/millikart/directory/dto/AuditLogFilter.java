package az.millikart.directory.dto;

import az.millikart.common.audit.AuditOutcome;
import java.time.Instant;

// null — без фильтра. companyId действует только у SYSTEM_ADMIN и AUDITOR.
public record AuditLogFilter(
        String entityType,
        String entityId,
        String search,
        AuditOutcome outcome,
        Instant from,
        Instant to,
        String action,
        String performedBy,
        String companyId,
        // Только то, что требует внимания: неподтверждённое и признаки атаки на вход.
        boolean attention
) {
}
