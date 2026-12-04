package az.millikart.directory.dto;

import az.millikart.directory.domain.TerminalStatus;

// Для подписей и выпадающих списков; права те же, что у списка терминалов.
public record TerminalOptionResponse(
        Integer id,
        String name,
        String login,
        String terminalRid,
        TerminalStatus status,
        // По ней администратор выбирает сотруднику терминалы его компании.
        String companyId,
        // По нему форма ссылки отключает DMS.
        boolean dmsAllowed
) {
}
