package az.millikart.directory.dto;

import java.util.List;

// Свободный логин для формы компании. login — с префиксом, merchants — названия его активных мерчантов.
public record ProviderLoginOption(String login, List<String> merchants) {
}
