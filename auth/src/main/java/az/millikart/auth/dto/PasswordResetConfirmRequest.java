package az.millikart.auth.dto;

import az.millikart.common.validation.ValidPassword;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

// Код — 6 цифр из приложения или резервный.
public record PasswordResetConfirmRequest(
        @NotBlank(message = "Reset link token is required")
        @Size(max = 128, message = "Reset link token is malformed")
        String token,
        @NotBlank(message = "New password is required")
        @ValidPassword
        String newPassword,
        @NotBlank(message = "Code is required")
        @Pattern(regexp = "\\d{6}|[A-Za-z0-9]{4}[- ]?[A-Za-z0-9]{4}", message = "Code must be 6 digits or a backup code")
        String code
) {

    @Override
    public String toString() {
        return "PasswordResetConfirmRequest[token=***, newPassword=***, code=***]";
    }
}
