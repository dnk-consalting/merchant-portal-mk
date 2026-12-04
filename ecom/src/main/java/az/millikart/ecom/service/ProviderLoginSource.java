package az.millikart.ecom.service;

import java.util.List;

public interface ProviderLoginSource {

    // Нужен полный список или исключение: с неполным живой логин компании перестанет проходить проверку.
    List<ProviderLoginRow> fetchMultiMerchantLogins();

    // Логин без префикса и одна его связь. У логина без связей поля связи пусты.
    record ProviderLoginRow(String login, String loginStatus, String linkStatus, String merchantRid,
                            String merchantTitle) {
    }
}
