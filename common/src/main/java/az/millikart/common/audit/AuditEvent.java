package az.millikart.common.audit;

import az.millikart.common.security.TraceIdFilter;
import az.millikart.common.web.ClientIpHolder;
import org.slf4j.MDC;

// Только для успеха: при откате событие не сработает, отказы писать через logDenied. Адрес и traceId берём здесь:
// слушатель не зависит от потока.
public record AuditEvent(
        String entityType,
        String entityId,
        String action,
        String performedBy,
        String companyId,
        String details,
        String clientIp,
        String traceId
) {

    public static AuditEvent of(String entityType, String entityId, String action,
                                String performedBy, String companyId, String details) {
        return new AuditEvent(entityType, entityId, action, performedBy, companyId, details,
                ClientIpHolder.get(), MDC.get(TraceIdFilter.MDC_TRACE_ID_KEY));
    }
}
