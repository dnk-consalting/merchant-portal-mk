package az.millikart.directory.dto;

import jakarta.validation.constraints.NotBlank;

// Номер выдаёт база, название и логин берутся из справочника провайдера, пароля у терминала нет.
public record CreateTerminalRequest(
        @NotBlank(message = "Company ID is required")
        String companyId,
        @NotBlank(message = "Provider terminal (merchantRid) is required")
        String merchantRid,
        // Разрешены ли DMS-ссылки; null — разрешены.
        Boolean dmsAllowed
) {
}
