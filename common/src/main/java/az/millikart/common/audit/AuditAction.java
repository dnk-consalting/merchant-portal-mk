package az.millikart.common.audit;

import java.util.Set;

// Словарь действий журнала (P3-2); почему не enum — в AuditEntity. ACCESS нет намеренно: отказ
// пишется тем действием, в котором отказали, иначе поиск по одному не находит другого.
// BLOCK/UNBLOCK — свои действия, а не текст в UPDATE.
public final class AuditAction {

    public static final String CREATE = "CREATE";
    public static final String READ = "READ";
    public static final String UPDATE = "UPDATE";
    public static final String DELETE = "DELETE";
    public static final String LIST = "LIST";
    public static final String BLOCK = "BLOCK";
    public static final String UNBLOCK = "UNBLOCK";
    public static final String LOGIN = "LOGIN";
    public static final String LOGOUT = "LOGOUT";
    public static final String LOCKOUT = "LOCKOUT";
    public static final String RATE_LIMIT = "RATE_LIMIT";
    public static final String TOKEN_REUSE = "TOKEN_REUSE";
    public static final String PASSWORD_CHANGE = "PASSWORD_CHANGE";
    public static final String CAPTURE = "CAPTURE";
    public static final String REFUND = "REFUND";
    public static final String CANCEL = "CANCEL";
    // Неизвестный исход денежной операции разрешён администратором после сверки с провайдером (Р-123).
    public static final String RESOLVE = "RESOLVE";
    // Статус платежа или ссылки сменился без отдельного действия: ответ эквайера, истечение срока, исчерпанный
    // лимит. Исполнитель — кто запустил опрос, иначе system (журнал аудита, этап 2).
    public static final String STATUS_CHANGE = "STATUS_CHANGE";
    // Запуск и штатная остановка сервиса — включение и выключение журнала (PCI DSS 10.2.1.6, Р-136).
    public static final String START = "START";
    public static final String STOP = "STOP";
    // Выгрузка журнала в файл — массовый доступ к журналу (PCI DSS 10.2.1.3, Р-137).
    public static final String EXPORT = "EXPORT";
    // Проверка цепочки журнала (Р-138): разрыв — исходом UNRESOLVED.
    public static final String VERIFY = "VERIFY";
    // Второй фактор входа (PCI DSS 8.4.2, Р-141): подключён владельцем при входе, сброшен администратором.
    public static final String MFA_ENROLL = "MFA_ENROLL";
    public static final String MFA_RESET = "MFA_RESET";
    // Новый набор резервных кодов второго фактора, выданный владельцу (Р-142).
    public static final String MFA_BACKUP_CODES = "MFA_BACKUP_CODES";
    // Восстановление пароля по почте и коду второго фактора (Р-144): запрос ссылки и смена пароля по ней.
    public static final String PASSWORD_RESET_REQUEST = "PASSWORD_RESET_REQUEST";
    public static final String PASSWORD_RESET = "PASSWORD_RESET";

    private static final Set<String> KNOWN = Set.of(
            CREATE, READ, UPDATE, DELETE, LIST, BLOCK, UNBLOCK,
            LOGIN, LOGOUT, LOCKOUT, RATE_LIMIT, TOKEN_REUSE, PASSWORD_CHANGE,
            CAPTURE, REFUND, CANCEL, RESOLVE, STATUS_CHANGE, START, STOP, EXPORT, VERIFY, MFA_ENROLL, MFA_RESET,
            MFA_BACKUP_CODES, PASSWORD_RESET_REQUEST, PASSWORD_RESET);

    private AuditAction() {
    }

    static boolean isKnown(String value) {
        return value != null && KNOWN.contains(value);
    }
}
