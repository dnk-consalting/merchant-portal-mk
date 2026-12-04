package az.millikart.common.audit;

import az.millikart.common.security.TraceIdFilter;
import az.millikart.common.web.ClientIpHolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

// Отказ и неизвестный исход пишутся в своей транзакции: основная откатится. Внутри HTTP-запроса запись ждёт его конца.
@Service
public class AuditLogService {

    private static final Logger log = LoggerFactory.getLogger(AuditLogService.class);

    // Для мониторинга: каждое появление — потерянная запись журнала.
    public static final String AUDIT_WRITE_FAILED_MARKER = "AUDIT_WRITE_FAILED";

    // Для мониторинга: entityType или action нет в словаре.
    public static final String AUDIT_OUTSIDE_DICTIONARY_MARKER = "AUDIT_OUTSIDE_DICTIONARY";

    // Равны ширине колонок в миграциях.
    private static final int ENTITY_TYPE_MAX = 50;
    private static final int ACTION_MAX = 50;
    private static final int ID_MAX = 255;
    private static final int DETAILS_MAX = 4000;

    private final AuditLogRepository auditLogRepository;
    // Звено цепочки пишется в той же транзакции, что и запись.
    private final AuditChain chain;

    // Не @Transactional: при вызове изнутри класса и из AuditOutbox аннотация не работает.
    private final TransactionTemplate ownTransaction;

    public AuditLogService(AuditLogRepository auditLogRepository,
                           PlatformTransactionManager transactionManager,
                           AuditChain chain) {
        this.auditLogRepository = auditLogRepository;
        this.chain = chain;
        this.ownTransaction = new TransactionTemplate(transactionManager);
        this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // Ошибки здесь не ловить: о них сообщают AuditLogWriter и writeReporting.
    public void recordSuccess(AuditEvent event) {
        warnIfOutsideDictionary(event.entityType(), event.action());
        AuditLog record = AuditLog.builder()
                .entityType(clip(event.entityType(), ENTITY_TYPE_MAX))
                .entityId(clip(event.entityId(), ID_MAX))
                .action(clip(event.action(), ACTION_MAX))
                .performedBy(clip(event.performedBy() != null ? event.performedBy() : "system", ID_MAX))
                .companyId(clip(event.companyId(), ID_MAX))
                .details(clip(event.details(), DETAILS_MAX))
                .clientIp(event.clientIp())
                .traceId(event.traceId())
                .outcome(AuditOutcome.SUCCESS)
                .build();
        if (AuditOutbox.defer(() -> writeReporting(record, "audit record"))) {
            return;
        }
        ownTransaction.executeWithoutResult(status -> chain.seal(auditLogRepository.save(record)));
    }

    // Звать прямо перед throw. companyId — компания исполнителя, не из запроса: иначе можно писать в чужой журнал.
    // Паролей и токенов в details не класть.
    public void logDenied(String entityType, String entityId, String action,
                          String performedBy, String companyId, String details) {
        warnIfOutsideDictionary(entityType, action);
        AuditLog record = AuditLog.builder()
                .entityType(clip(entityType, ENTITY_TYPE_MAX))
                .entityId(clip(entityId, ID_MAX))
                .action(clip(action, ACTION_MAX))
                .performedBy(clip(performedBy != null ? performedBy : "system", ID_MAX))
                .companyId(clip(companyId, ID_MAX))
                .details(clip(details, DETAILS_MAX))
                .clientIp(ClientIpHolder.get())
                .traceId(MDC.get(TraceIdFilter.MDC_TRACE_ID_KEY))
                .outcome(AuditOutcome.DENIED)
                .build();
        Runnable write = () -> writeReporting(record, "denial record");
        if (!AuditOutbox.defer(write)) {
            write.run();
        }
    }

    // Деньги могли уйти, а операция откатится: эта запись — единственный след. Её разбирают вручную.
    public void logUnresolved(String entityType, String entityId, String action,
                              String performedBy, String companyId, String details) {
        warnIfOutsideDictionary(entityType, action);
        AuditLog record = AuditLog.builder()
                .entityType(clip(entityType, ENTITY_TYPE_MAX))
                .entityId(clip(entityId, ID_MAX))
                .action(clip(action, ACTION_MAX))
                .performedBy(clip(performedBy != null ? performedBy : "system", ID_MAX))
                .companyId(clip(companyId, ID_MAX))
                .details(clip(details, DETAILS_MAX))
                .clientIp(ClientIpHolder.get())
                .traceId(MDC.get(TraceIdFilter.MDC_TRACE_ID_KEY))
                .outcome(AuditOutcome.UNRESOLVED)
                .build();
        Runnable write = () -> writeReporting(record, "record");
        if (!AuditOutbox.defer(write)) {
            write.run();
        }
    }

    // Эквайер отклонил возврат или списание: без этой записи попытки в журнале не видно.
    public void logDeclined(String entityType, String entityId, String action,
                            String performedBy, String companyId, String details) {
        warnIfOutsideDictionary(entityType, action);
        AuditLog record = AuditLog.builder()
                .entityType(clip(entityType, ENTITY_TYPE_MAX))
                .entityId(clip(entityId, ID_MAX))
                .action(clip(action, ACTION_MAX))
                .performedBy(clip(performedBy != null ? performedBy : "system", ID_MAX))
                .companyId(clip(companyId, ID_MAX))
                .details(clip(details, DETAILS_MAX))
                .clientIp(ClientIpHolder.get())
                .traceId(MDC.get(TraceIdFilter.MDC_TRACE_ID_KEY))
                .outcome(AuditOutcome.DECLINED)
                .build();
        Runnable write = () -> writeReporting(record, "decline record");
        if (!AuditOutbox.defer(write)) {
            write.run();
        }
    }

    // Ошибку не пробрасывать: сбой журнала не должен ломать операцию.
    private void writeReporting(AuditLog record, String what) {
        try {
            ownTransaction.executeWithoutResult(status -> chain.seal(auditLogRepository.save(record)));
        } catch (Exception e) {
            log.error("{}: {} lost for {} {} {} by {}: {}",
                    AUDIT_WRITE_FAILED_MARKER, what, record.getAction(), record.getEntityType(),
                    record.getEntityId(), record.getPerformedBy(), e.getMessage(), e);
        }
    }

    // Только предупреждение: опечатка в названии не должна ронять операцию и терять запись.
    private static void warnIfOutsideDictionary(String entityType, String action) {
        if (!AuditEntity.isKnown(entityType)) {
            log.warn("{}: entityType '{}' is not in AuditEntity; the record is written as is",
                    AUDIT_OUTSIDE_DICTIONARY_MARKER, entityType);
        }
        if (!AuditAction.isKnown(action)) {
            log.warn("{}: action '{}' is not in AuditAction; the record is written as is",
                    AUDIT_OUTSIDE_DICTIONARY_MARKER, action);
        }
    }

    // Длинную строку обрезаем: иначе вставка упадёт и вместо отказа будет 500.
    private static String clip(String value, int max) {
        return value != null && value.length() > max ? value.substring(0, max) : value;
    }
}
