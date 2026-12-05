package az.millikart.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

// Токен шага входа выдаётся после верного пароля.
public record MfaSetupRequest(
        @NotBlank(message = "Sign-in step token is required")
        @Size(max = 128, message = "Sign-in step token is malformed")
        String mfaToken
) {

    // Токен не должен попасть в лог через toString.
    @Override
    public String toString() {
        return "MfaSetupRequest[mfaToken=***]";
    }
}
