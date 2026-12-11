package az.millikart.auth.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

// null — поле не меняется. Компанию и clientId не сменить.
public record UpdateApiClientRequest(
        @Size(max = 255, message = "Name must be at most 255 characters")
        String name,

        @Size(max = 500, message = "At most 500 terminals can be assigned")
        List<@NotNull(message = "Terminal ID must not be null") Integer> terminalIds,

        Boolean dmsLinksAllowed
) {
}
