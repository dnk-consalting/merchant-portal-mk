package az.millikart.auth.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

// Ответ всегда одинаковый. Логину не доверять: его может прислать кто угодно.
public record PasswordResetRequest(
        @NotBlank(message = "Username is required")
        @Email(message = "Username must be a valid email address")
        @Size(max = 255, message = "Username is too long")
        String username
) {
}
