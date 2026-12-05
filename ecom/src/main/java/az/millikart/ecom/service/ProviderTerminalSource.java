package az.millikart.ecom.service;

import java.util.List;

public interface ProviderTerminalSource {

    // Нужен полный список или исключение: кого в нём нет, тот считается выключенным, и неполный погасит живые
    // терминалы.
    List<ProviderTerminalRow> fetchActive();

    // rid — мерчант, terminalRid — номер терминала, с ним создаётся заказ.
    record ProviderTerminalRow(String rid, String title, String login, String terminalRid) {
    }
}
