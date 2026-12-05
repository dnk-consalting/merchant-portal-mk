package az.millikart.txpg.dto;

// UNREACHABLE — провайдер не ответил или вернул пустой 5xx. Не выдавать это за неверный пароль.
public record TerminalCheckResult(Outcome outcome, String providerErrorCode, String providerMessage) {

    public enum Outcome {
        OK,
        INVALID_CREDENTIALS,
        REJECTED,
        UNREACHABLE
    }

    public static TerminalCheckResult ok() {
        return new TerminalCheckResult(Outcome.OK, null, null);
    }

    public static TerminalCheckResult unreachable(String message) {
        return new TerminalCheckResult(Outcome.UNREACHABLE, null, message);
    }
}
