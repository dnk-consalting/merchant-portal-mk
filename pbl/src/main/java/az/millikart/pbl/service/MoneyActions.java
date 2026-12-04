package az.millikart.pbl.service;

import static az.millikart.common.money.MoneyActionReason.ALREADY_CAPTURED;
import static az.millikart.common.money.MoneyActionReason.CAPTURED_UNKNOWN;
import static az.millikart.common.money.MoneyActionReason.CAPTURE_FIRST;
import static az.millikart.common.money.MoneyActionReason.FULLY_REFUNDED;
import static az.millikart.common.money.MoneyActionReason.IN_PROGRESS;
import static az.millikart.common.money.MoneyActionReason.NO_PROVIDER_CREDENTIALS;
import static az.millikart.common.money.MoneyActionReason.NO_RIGHTS;
import static az.millikart.common.money.MoneyActionReason.OUTCOME_UNKNOWN;
import static az.millikart.common.money.MoneyActionReason.TERMINAL_NOT_IN_PORTAL;

import az.millikart.common.money.MoneyActionRoles;
import az.millikart.common.money.OperationActions;
import az.millikart.common.money.OperationActions.Action;
import az.millikart.common.security.Role;
import az.millikart.pbl.domain.MoneyOperationAttempt;
import az.millikart.pbl.domain.TransactionStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Set;

// Правила кнопок возврата и списания. Те же проверки — в refund и completeDms: менять вместе.
final class MoneyActions {

    // У холда возврат виден, чтобы подсказать «сначала спишите».
    private static final Set<TransactionStatus> REFUND_VISIBLE = EnumSet.of(TransactionStatus.SUCCESS,
            TransactionStatus.PARTIALLY_REFUNDED, TransactionStatus.REFUNDED, TransactionStatus.AUTHORIZED);

    // PENDING тоже: холд мог уже появиться, перед списанием спросим эквайера.
    private static final Set<TransactionStatus> CAPTURE_VISIBLE = EnumSet.of(TransactionStatus.PENDING,
            TransactionStatus.AUTHORIZED, TransactionStatus.SUCCESS, TransactionStatus.PARTIALLY_REFUNDED,
            TransactionStatus.REFUNDED);

    private static final Set<TransactionStatus> CAPTURABLE = EnumSet.of(TransactionStatus.PENDING, TransactionStatus.AUTHORIZED);

    private MoneyActions() {
    }

    // terminalKnown — терминал есть в портале; credentialsPresent — у его компании есть логин и пароль провайдера.
    record Facts(TransactionStatus status, boolean dms, BigDecimal amount, BigDecimal capturedAmount,
                 BigDecimal refundedAmount, Role role, boolean terminalKnown, boolean credentialsPresent,
                 MoneyOperationAttempt attempt, Instant now) {
    }

    static OperationActions decide(Facts facts) {
        return new OperationActions(refund(facts), capture(facts), unresolved(facts));
    }

    private static Action refund(Facts facts) {
        if (!REFUND_VISIBLE.contains(facts.status())) {
            return null;
        }
        if (facts.role() == null || !MoneyActionRoles.REFUND.contains(facts.role())) {
            return Action.disabled(NO_RIGHTS);
        }
        if (facts.attempt() != null) {
            return Action.disabled(facts.attempt().outcomeUnknown(facts.now()) ? OUTCOME_UNKNOWN : IN_PROGRESS);
        }
        if (facts.status() == TransactionStatus.AUTHORIZED) {
            return Action.disabled(CAPTURE_FIRST);
        }
        BigDecimal base = facts.capturedAmount() != null ? facts.capturedAmount() : facts.amount();
        BigDecimal left = base.subtract(facts.refundedAmount() != null ? facts.refundedAmount() : BigDecimal.ZERO);
        if (left.signum() <= 0) {
            return Action.disabled(FULLY_REFUNDED);
        }
        // Списанная сумма неизвестна — возврат закрыт: по сумме холда могли бы вернуть лишнее.
        if (facts.dms() && facts.capturedAmount() == null) {
            return Action.disabled(CAPTURED_UNKNOWN);
        }
        Action unreachable = providerUnreachable(facts);
        return unreachable != null ? unreachable : Action.enabled(left);
    }

    private static Action capture(Facts facts) {
        if (!facts.dms() || !CAPTURE_VISIBLE.contains(facts.status())) {
            return null;
        }
        if (facts.role() == null || !MoneyActionRoles.CAPTURE.contains(facts.role())) {
            return Action.disabled(NO_RIGHTS);
        }
        if (facts.attempt() != null) {
            return Action.disabled(facts.attempt().outcomeUnknown(facts.now()) ? OUTCOME_UNKNOWN : IN_PROGRESS);
        }
        if (!CAPTURABLE.contains(facts.status())) {
            return Action.disabled(ALREADY_CAPTURED);
        }
        Action unreachable = providerUnreachable(facts);
        return unreachable != null ? unreachable : Action.enabled(facts.amount());
    }

    private static Action providerUnreachable(Facts facts) {
        if (!facts.terminalKnown()) {
            return Action.disabled(TERMINAL_NOT_IN_PORTAL);
        }
        if (!facts.credentialsPresent()) {
            return Action.disabled(NO_PROVIDER_CREDENTIALS);
        }
        return null;
    }

    private static OperationActions.Unresolved unresolved(Facts facts) {
        MoneyOperationAttempt attempt = facts.attempt();
        if (attempt == null) {
            return null;
        }
        boolean unknown = attempt.outcomeUnknown(facts.now());
        return new OperationActions.Unresolved(attempt.getKind().name(), attempt.getAmount(),
                (unknown ? MoneyOperationAttempt.State.UNKNOWN : MoneyOperationAttempt.State.IN_PROGRESS).name(),
                attempt.getStartedAt(), attempt.getStartedBy(), unknown && facts.role() == Role.SYSTEM_ADMIN);
    }
}
