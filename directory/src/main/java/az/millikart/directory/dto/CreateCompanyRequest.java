package az.millikart.directory.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

// Без логина и пароля к провайдеру компания не примет ни одного платежа. Логин — с префиксом. Длина пароля ограничена:
// шифротекст должен влезть в колонку.
public record CreateCompanyRequest(
        @NotBlank(message = "Company ID is required")
        @Size(max = 255, message = "Company ID must be at most 255 characters")
        String id,
        @NotBlank(message = "Company name is required")
        @Size(max = 255, message = "Company name must be at most 255 characters")
        String name,
        @NotBlank(message = "Provider login is required")
        String providerLogin,
        @NotBlank(message = "Provider password is required")
        @Size(max = 100, message = "Provider password must be at most 100 characters")
        String providerPassword,
        // VÖEN для чека: необязателен, но если задан — ровно 10 цифр.
        @Pattern(regexp = "\\d{10}", message = "Tax ID (VÖEN) must be exactly 10 digits")
        String taxId
) {
    // Чтобы пароль не попал в логи и сообщения об ошибках.
    @Override
    public String toString() {
        return "CreateCompanyRequest[id=" + id + ", name=" + name + ", providerLogin=" + providerLogin
                + ", providerPassword=********, taxId=" + taxId + "]";
    }
}
