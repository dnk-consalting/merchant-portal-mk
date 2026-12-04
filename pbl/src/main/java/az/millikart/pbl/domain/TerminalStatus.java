package az.millikart.pbl.domain;

// BLOCKED запрещает только новые платежи. В опрос статуса, списание и возврат проверку не добавлять: деньги застрянут
// на карте.
public enum TerminalStatus {
    ACTIVE,
    BLOCKED
}
