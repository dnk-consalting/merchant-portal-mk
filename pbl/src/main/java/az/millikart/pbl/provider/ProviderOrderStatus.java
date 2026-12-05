package az.millikart.pbl.provider;

import java.util.Map;

// Незнакомый статус — UNKNOWN, а не FAILED. Регистр и пробелы не приводить: другое написание — другой статус.
public final class ProviderOrderStatus {

    public enum ProviderOrderOutcome {
        PAID,
        AUTHORIZED,
        FAILED_FINAL,
        NON_FINAL,
        // Деньги двигали мимо портала, сколько вернулось — неизвестно: наш статус не менять, FAILED не ставить.
        SETTLED_OTHER,
        // Сюда же null, пустое и не-строки.
        UNKNOWN
    }

    private static final String FULLY_PAID = "FullyPaid";

    // Cleared и Authorized не удалять: на них держится DMS, хотя в контракте их нет.
    private static final String CLEARED = "Cleared";

    private static final String AUTHORIZED = "Authorized";

    // Failed и Declined контрактом не подтверждены.
    private static final String REJECTED = "Rejected";
    private static final String EXPIRED = "Expired";
    private static final String FAILED = "Failed";
    private static final String DECLINED = "Declined";

    // Заказ есть, карту ещё не вводили.
    private static final String PREPARING = "Preparing";

    // PartPaid — частичная отмена или возврат, Cancelled — полная отмена, Refused — полный возврат, Closed — заказ
    // закрыт.
    private static final String PART_PAID = "PartPaid";
    private static final String CANCELLED = "Cancelled";
    private static final String CANCELED_LEGACY_SPELLING = "Canceled";
    private static final String REFUSED = "Refused";
    private static final String CLOSED = "Closed";

    private static final Map<String, ProviderOrderOutcome> BY_STATUS = Map.ofEntries(
            Map.entry(FULLY_PAID, ProviderOrderOutcome.PAID),
            Map.entry(CLEARED, ProviderOrderOutcome.PAID),
            Map.entry(AUTHORIZED, ProviderOrderOutcome.AUTHORIZED),
            Map.entry(REJECTED, ProviderOrderOutcome.FAILED_FINAL),
            Map.entry(EXPIRED, ProviderOrderOutcome.FAILED_FINAL),
            Map.entry(FAILED, ProviderOrderOutcome.FAILED_FINAL),
            Map.entry(DECLINED, ProviderOrderOutcome.FAILED_FINAL),
            Map.entry(PREPARING, ProviderOrderOutcome.NON_FINAL),
            Map.entry(PART_PAID, ProviderOrderOutcome.SETTLED_OTHER),
            Map.entry(CANCELLED, ProviderOrderOutcome.SETTLED_OTHER),
            Map.entry(CANCELED_LEGACY_SPELLING, ProviderOrderOutcome.SETTLED_OTHER),
            Map.entry(REFUSED, ProviderOrderOutcome.SETTLED_OTHER),
            Map.entry(CLOSED, ProviderOrderOutcome.SETTLED_OTHER)
    );

    private ProviderOrderStatus() {}

    // raw бывает null и не строкой; результат не null.
    public static ProviderOrderOutcome classify(Object raw) {
        if (!(raw instanceof String status)) {
            return ProviderOrderOutcome.UNKNOWN;
        }
        return BY_STATUS.getOrDefault(status, ProviderOrderOutcome.UNKNOWN);
    }
}
