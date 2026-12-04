package az.millikart.directory.domain;

// Кто последним поставил статус. MANUAL — человек, такую блокировку сверка не снимает. PROVIDER — сверка, она же и
// снимет.
public enum TerminalStatusSource {
    MANUAL,
    PROVIDER
}
