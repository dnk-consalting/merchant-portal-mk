package az.millikart.common.audit;

import java.util.ArrayList;
import java.util.List;
import org.springframework.transaction.support.TransactionSynchronizationManager;

// Запись посреди запроса берёт второе соединение из пула: при многих отказах сразу запросы ждут друг друга, и записи
// теряются.
final class AuditOutbox {

    private static final ThreadLocal<List<Runnable>> PENDING = new ThreadLocal<>();

    private AuditOutbox() {
    }

    static void open() {
        PENDING.set(new ArrayList<>());
    }

    // true — запись отложена до конца запроса. Вне запроса или транзакции можно писать сразу.
    static boolean defer(Runnable write) {
        List<Runnable> pending = PENDING.get();
        if (pending == null || !TransactionSynchronizationManager.isActualTransactionActive()) {
            return false;
        }
        pending.add(write);
        return true;
    }

    static List<Runnable> close() {
        List<Runnable> pending = PENDING.get();
        PENDING.remove();
        return pending != null ? pending : List.of();
    }
}
