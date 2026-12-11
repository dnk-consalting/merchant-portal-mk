package az.millikart.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

// Длины ограничены: clientId из неудачного запроса попадает в журнал.
public record ApiTokenRequest(
        @NotBlank(message = "clientId is required")
        @Size(max = 64, message = "clientId must be at most 64 characters")
        String clientId,

        @NotBlank(message = "clientSecret is required")
        @Size(max = 256, message = "clientSecret must be at most 256 characters")
        String clientSecret
) {

    @Override
    public String toString() {
        return "ApiTokenRequest[clientId=" + clientId + ", clientSecret=***]";
    }
}
