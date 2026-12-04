package az.millikart.common.audit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

// Успех пишется после коммита. fallbackExecution: событие вне транзакции пишется сразу, а не теряется.
@Component
public class AuditLogWriter {

    private static final Logger log = LoggerFactory.getLogger(AuditLogWriter.class);

    private final AuditLogService auditLogService;

    public AuditLogWriter(AuditLogService auditLogService) {
        this.auditLogService = auditLogService;
    }

    // Ошибку ловить здесь: иначе выполненное действие выглядело бы сбоем. Транзакцию открывает recordSuccess, чтобы
    // сбой коммита попал в catch.
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void on(AuditEvent event) {
        try {
            auditLogService.recordSuccess(event);
        } catch (Exception e) {
            log.error("{}: audit record lost for {} {} {} by {}: {}",
                    AuditLogService.AUDIT_WRITE_FAILED_MARKER, event.action(), event.entityType(),
                    event.entityId(), event.performedBy(), e.getMessage(), e);
        }
    }
}
