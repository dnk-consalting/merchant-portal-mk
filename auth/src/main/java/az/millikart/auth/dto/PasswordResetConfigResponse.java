package az.millikart.auth.dto;

// Сроки на экране брать только отсюда.
public record PasswordResetConfigResponse(boolean enabled, long linkTtlMinutes, long resendAfterMinutes) {
}
