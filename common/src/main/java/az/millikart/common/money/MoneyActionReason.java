package az.millikart.common.money;

// Новое значение добавить и во фронтенд (types/transaction.ts), и в переводы на три языка.
public enum MoneyActionReason {
    NO_RIGHTS,
    TERMINAL_NOT_IN_PORTAL,
    NO_PROVIDER_CREDENTIALS,
    FULLY_REFUNDED,
    CAPTURE_FIRST,
    ALREADY_CAPTURED,
    // Оплаченный DMS без списанной суммы; только в pbl.
    CAPTURED_UNKNOWN,
    OUTCOME_UNKNOWN,
    IN_PROGRESS
}
