package az.millikart.common.web;

// Чтобы не передавать адрес через каждый метод.
public final class ClientIpHolder {

    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

    private ClientIpHolder() {
    }

    public static void set(String clientIp) {
        CURRENT.set(clientIp);
    }

    // Вне запроса null, это не ошибка.
    public static String get() {
        return CURRENT.get();
    }

    // Звать только в finally ClientIpFilter: иначе адрес попадёт в следующий запрос.
    public static void clear() {
        CURRENT.remove();
    }
}
