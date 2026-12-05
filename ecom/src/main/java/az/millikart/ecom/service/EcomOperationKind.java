package az.millikart.ecom.service;

import az.millikart.ecom.repository.TxpgStatementRow;
import java.util.List;

// Смотрим trantype, phase и voidkind вместе: у всех покупок trantype = Purchase. Незнакомое — UNKNOWN, а не
// исключение: оно уронило бы выписку.
public enum EcomOperationKind {
    // Холд, денег не списывает.
    AUTHORIZATION,
    // Списание холда, их может быть несколько.
    CAPTURE,
    // Оплата одним сообщением (SMS).
    PURCHASE,
    // С phase Auth снимает холд или его часть, с Single или Clearing отменяет покупку или списание.
    REVERSAL,
    REFUND,
    // Не разобрано: в истории видна, в деньги заказа не входит.
    UNKNOWN;

    // Из этих списков строится и SQL-фильтр. Новую пару добавлять только сюда.
    public static final List<TypePhase> AUTHORIZATION_SIGNS = List.of(
            new TypePhase("Purchase", "Auth"),
            new TypePhase("Authorization", "Auth"));

    public static final List<TypePhase> PURCHASE_SIGNS = List.of(
            new TypePhase("Purchase", "Single"));

    public static final List<TypePhase> CAPTURE_SIGNS = List.of(
            new TypePhase("Purchase", "Clearing"),
            // Так списание пишет шлюз, устроенный как прод; clearamt положительный.
            new TypePhase("Capture", "Charge"));

    // record сравнивает и пустые поля, поэтому contains не падает на null.
    public record TypePhase(String type, String phase) {
    }

    public static EcomOperationKind of(TxpgStatementRow row) {
        if (row.voidKind() != null && !row.voidKind().isBlank()) {
            return REVERSAL;
        }
        String type = row.tranType();
        String phase = row.phase();
        if ("Refund".equals(type)) {
            return REFUND;
        }
        TypePhase pair = new TypePhase(type, phase);
        if (CAPTURE_SIGNS.contains(pair)) {
            return CAPTURE;
        }
        if (AUTHORIZATION_SIGNS.contains(pair)) {
            return AUTHORIZATION;
        }
        return PURCHASE_SIGNS.contains(pair) ? PURCHASE : UNKNOWN;
    }
}
