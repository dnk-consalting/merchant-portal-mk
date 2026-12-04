package az.millikart.common.audit;

public enum AuditOutcome {
    SUCCESS,
    DENIED,
    // Исход у эквайера неизвестен, разбирают вручную. Пишет только logUnresolved.
    UNRESOLVED,
    // Эквайер отказал: деньги не двигались, повторить безопасно. DENIED — это отказ портала в доступе. Пишет только
    // logDeclined.
    DECLINED
}
