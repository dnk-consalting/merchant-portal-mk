package az.millikart.pbl;

import az.millikart.common.audit.AuditLog;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

// Только для тестов: приложению нельзя менять и удалять записи журнала.
public interface AuditLogTestRepository extends JpaRepository<AuditLog, UUID> {
}
