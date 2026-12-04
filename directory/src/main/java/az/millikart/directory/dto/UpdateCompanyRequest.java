package az.millikart.directory.dto;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

// Пустые поля не меняются. Пароль к провайдеру можно только записать, прочитать его нельзя никому.
public record UpdateCompanyRequest(
        @Size(max = 255, message = "Company name must be at most 255 characters")
        String name,
        String status,
        String providerLogin,
        @Size(max = 100, message = "Provider password must be at most 100 characters")
        String providerPassword,
        // Пусто — не менять, иначе ровно 10 цифр.
        @Pattern(regexp = "(\\d{10})?", message = "Tax ID (VÖEN) must be exactly 10 digits")
        String taxId
) {
    @Override
    public String toString() {
        return "UpdateCompanyRequest[name=" + name + ", status=" + status + ", providerLogin=" + providerLogin
                + ", providerPassword=" + (providerPassword == null ? null : "********") + ", taxId=" + taxId + "]";
    }
}
