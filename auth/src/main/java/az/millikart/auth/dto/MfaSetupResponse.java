package az.millikart.auth.dto;

// Секрет отдаётся один раз, при подключении: текстом для ручного ввода и адресом для QR-кода.
public record MfaSetupResponse(
        String secret,
        String otpauthUri
) {

    @Override
    public String toString() {
        return "MfaSetupResponse[secret=***, otpauthUri=***]";
    }
}
