package az.millikart.common.audit;

import java.util.UUID;
import org.springframework.data.repository.Repository;

// Не расширять до CrudRepository: записи журнала нельзя менять и удалять.
@org.springframework.stereotype.Repository
public interface AuditLogRepository extends Repository<AuditLog, UUID> {

    AuditLog save(AuditLog auditLog);
}
