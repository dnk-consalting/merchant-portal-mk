package az.millikart.directory.repository;

import az.millikart.common.audit.AuditLog;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.repository.Repository;

// Только чтение. JpaRepository и JpaSpecificationExecutor не наследовать: у них есть delete, а журнал стирать нельзя.
@org.springframework.stereotype.Repository
public interface AuditLogQueryRepository extends Repository<AuditLog, UUID> {

    Page<AuditLog> findAll(Specification<AuditLog> specification, Pageable pageable);
}
