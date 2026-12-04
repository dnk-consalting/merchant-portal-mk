package az.millikart.ecom.dto;

// Если мерчанта нет в слепке терминалов, название берётся из слепка логинов, номера и логина нет.
public record EcomTerminalResponse(
        String merchantRid,
        String title,
        String login,
        String terminalRid
) {
}
