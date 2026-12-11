package az.millikart.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

public record CreateApiClientRequest(
        @NotBlank(message = "Name is required")
        @Size(max = 255, message = "Name must be at most 255 characters")
        String name,

        @NotBlank(message = "Company is required")
        String companyId,

        // Обязательны: клиент без терминалов не видит ничего. Только терминалы его компании.
        @Size(max = 500, message = "At most 500 terminals can be assigned")
        List<@NotNull(message = "Terminal ID must not be null") Integer> terminalIds,

        // null — запрещено.
        Boolean dmsLinksAllowed
) {
}
