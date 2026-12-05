package az.millikart.auth.dto;

// Проверок нет намеренно: logout всегда отвечает 204, чтобы не выдавать, есть ли такой токен.
public record LogoutRequest(
        String refreshToken
) {
}
