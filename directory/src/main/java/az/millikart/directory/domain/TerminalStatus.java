package az.millikart.directory.domain;

// Терминалы не удаляются: на них есть ссылки. BLOCKED запрещает только новые платежи; списание, возврат и опрос
// статуса работают.
public enum TerminalStatus {
    ACTIVE,
    BLOCKED
}
