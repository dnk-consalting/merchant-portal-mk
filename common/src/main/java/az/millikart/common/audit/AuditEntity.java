package az.millikart.common.audit;

import java.util.Set;

// Не enum: чтение старой строки с незнакомым значением упало бы.
public final class AuditEntity {

    // AUTH — вход и выход, USER — изменения учётки. entityId у AUTH всегда логин, у отказов по списку — "ALL".
    public static final String USER = "USER";
    public static final String AUTH = "AUTH";
    public static final String COMPANY = "COMPANY";
    public static final String TERMINAL = "TERMINAL";
    public static final String PAYMENT_LINK = "PAYMENT_LINK";
    public static final String TRANSACTION = "TRANSACTION";
    public static final String AUDIT_LOG = "AUDIT_LOG";
    // Заказ из выписки, которого нет среди операций портала; entityId — номер заказа.
    public static final String PROVIDER_ORDER = "PROVIDER_ORDER";
    // entityId — экземпляр «сервис@хост».
    public static final String SERVICE = "SERVICE";
    // Клиент внешнего API; entityId — его clientId, он же исполнитель действий клиента.
    public static final String API_CLIENT = "API_CLIENT";

    private static final Set<String> KNOWN = Set.of(
            USER, AUTH, COMPANY, TERMINAL, PAYMENT_LINK, TRANSACTION, AUDIT_LOG, PROVIDER_ORDER, SERVICE, API_CLIENT);

    private AuditEntity() {
    }

    static boolean isKnown(String value) {
        return value != null && KNOWN.contains(value);
    }
}
