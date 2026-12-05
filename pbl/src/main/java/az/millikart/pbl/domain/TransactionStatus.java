package az.millikart.pbl.domain;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

public enum TransactionStatus {
    PENDING,
    AUTHORIZED,
    SUCCESS,
    FAILED,
    PARTIALLY_REFUNDED,
    REFUNDED;

    // Платёж состоялся. Не сужать до SUCCESS: возврат освободил бы место, и ссылку оплатили бы лишний раз. Холда здесь
    // нет: деньги ещё не взяты.
    public static final Set<TransactionStatus> PAID_STATUSES =
            Collections.unmodifiableSet(EnumSet.of(SUCCESS, REFUNDED, PARTIALLY_REFUNDED));

    // Что занимает место в лимите ссылки. Строить из PAID_STATUSES: если наборы разойдутся, ссылку с холдом откроют
    // ещё раз.
    public static final Set<TransactionStatus> SLOT_OCCUPYING_STATUSES = slotOccupying();

    private static Set<TransactionStatus> slotOccupying() {
        EnumSet<TransactionStatus> statuses = EnumSet.copyOf(PAID_STATUSES);
        statuses.add(AUTHORIZED);
        return Collections.unmodifiableSet(statuses);
    }
}
