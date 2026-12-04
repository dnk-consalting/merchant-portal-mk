package az.millikart.common.money;

import java.math.BigDecimal;
import java.time.Instant;

// Правила кнопок решает сервер, экран их только показывает. null — кнопки нет. Приходит только с одной операцией, не в
// списках.
public record OperationActions(
        Action refund,
        Action capture,
        // Пока она есть, обе кнопки выключены.
        Unresolved unresolved
) {

    // У активной кнопки reason — null; maxAmount есть только у активной.
    public record Action(boolean enabled, String reason, BigDecimal maxAmount) {

        public static Action enabled(BigDecimal maxAmount) {
            return new Action(true, null, maxAmount);
        }

        public static Action disabled(MoneyActionReason reason) {
            return new Action(false, reason.name(), null);
        }
    }

    // state — IN_PROGRESS или UNKNOWN. resolvable — может ли этот пользователь отметить итог.
    public record Unresolved(String kind, BigDecimal amount, String state, Instant startedAt, String startedBy,
                             boolean resolvable) {
    }
}
