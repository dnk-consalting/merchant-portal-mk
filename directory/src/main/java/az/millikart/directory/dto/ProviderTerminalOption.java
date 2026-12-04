package az.millikart.directory.dto;

// rid — мерчант, terminalRid — номер терминала у провайдера.
public record ProviderTerminalOption(String rid, String title, String login, String terminalRid) {
}
