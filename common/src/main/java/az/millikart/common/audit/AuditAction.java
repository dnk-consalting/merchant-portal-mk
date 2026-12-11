package az.millikart.common.audit;

import java.util.Set;

// ACCESS не заводить: отказ пишется тем действием, в котором отказали, иначе поиск его не найдёт.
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
    // Администратор сверил неизвестный исход денежной операции с провайдером и отметил итог.
    public static final String RESOLVE = "RESOLVE";
    // Статус сменился сам: ответ эквайера, срок или лимит. Исполнитель — кто запустил опрос, иначе system.
    public static final String STATUS_CHANGE = "STATUS_CHANGE";
    // Запуск и остановка сервиса — это включение и выключение журнала (PCI DSS 10.2.1.6).
    public static final String START = "START";
    public static final String STOP = "STOP";
    // Выгрузка журнала в файл (PCI DSS 10.2.1.3).
    public static final String EXPORT = "EXPORT";
    // Проверка цепочки журнала; разрыв пишется как UNRESOLVED.
    public static final String VERIFY = "VERIFY";
    // Подключение и сброс второго фактора (PCI DSS 8.4.2).
    public static final String MFA_ENROLL = "MFA_ENROLL";
    public static final String MFA_RESET = "MFA_RESET";
    // Владелец получил новый набор резервных кодов.
    public static final String MFA_BACKUP_CODES = "MFA_BACKUP_CODES";
    // Восстановление пароля по почте: запрос ссылки и смена пароля.
    public static final String PASSWORD_RESET_REQUEST = "PASSWORD_RESET_REQUEST";
    public static final String PASSWORD_RESET = "PASSWORD_RESET";
    // Клиенту внешнего API выдан новый секрет, прежний перестал действовать.
    public static final String SECRET_CHANGE = "SECRET_CHANGE";

    private static final Set<String> KNOWN = Set.of(
            CREATE, READ, UPDATE, DELETE, LIST, BLOCK, UNBLOCK,
            LOGIN, LOGOUT, LOCKOUT, RATE_LIMIT, TOKEN_REUSE, PASSWORD_CHANGE,
            CAPTURE, REFUND, CANCEL, RESOLVE, STATUS_CHANGE, START, STOP, EXPORT, VERIFY, MFA_ENROLL, MFA_RESET,
            MFA_BACKUP_CODES, PASSWORD_RESET_REQUEST, PASSWORD_RESET, SECRET_CHANGE);

    private AuditAction() {
    }

    static boolean isKnown(String value) {
        return value != null && KNOWN.contains(value);
    }
}
