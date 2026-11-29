package az.millikart.auth.dto;

// Включено ли восстановление пароля и его сроки (Р-144): по ним форма входа показывает ссылку «Забыли пароль?»,
// а экран — сроки ссылки и повторного письма. Числа на экране — только отсюда.
public record PasswordResetConfigResponse(boolean enabled, long linkTtlMinutes, long resendAfterMinutes) {
}
