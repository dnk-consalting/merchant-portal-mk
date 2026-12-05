package az.millikart.directory;

import az.millikart.common.audit.AuditLog;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

// Полный доступ к журналу только для тестов: читать записи и чистить таблицу. Приложению так нельзя.
public interface AuditLogTestRepository extends JpaRepository<AuditLog, UUID> {
}
