package az.millikart.auth.dto;

import java.util.List;

// Сроки в секундах, refreshToken одноразовый. Если нужна смена пароля или код второго фактора, токенов в ответе нет.
// Резервные коды приходят один раз, при подключении фактора.
public record LoginResponse(
        String token,
        long expiresIn,
        String role,
        String refreshToken,
        long refreshExpiresIn,
        long sessionExpiresIn,
        boolean passwordChangeRequired,
        boolean mfaRequired,
        boolean mfaSetupRequired,
        String mfaToken,
        List<String> backupCodes,
        Long backupCodesLeft
) {

    public static LoginResponse passwordChangeRequired(String role) {
        return new LoginResponse(null, 0, role, null, 0, 0, true, false, false, null, null, null);
    }

    public static LoginResponse secondFactorRequired(String role, String mfaToken, boolean setupRequired) {
        return new LoginResponse(null, 0, role, null, 0, 0, false, true, setupRequired, mfaToken, null, null);
    }

    public LoginResponse withBackupCodes(List<String> codes) {
        return new LoginResponse(token, expiresIn, role, refreshToken, refreshExpiresIn, sessionExpiresIn,
                passwordChangeRequired, mfaRequired, mfaSetupRequired, mfaToken, List.copyOf(codes), backupCodesLeft);
    }

    public LoginResponse withBackupCodesLeft(long left) {
        return new LoginResponse(token, expiresIn, role, refreshToken, refreshExpiresIn, sessionExpiresIn,
                passwordChangeRequired, mfaRequired, mfaSetupRequired, mfaToken, backupCodes, left);
    }

    // Токены не должны попасть в лог через toString.
    @Override
    public String toString() {
        return "LoginResponse[token=" + (token == null ? null : "***") + ", expiresIn=" + expiresIn
                + ", role=" + role + ", refreshToken=" + (refreshToken == null ? null : "***")
                + ", refreshExpiresIn=" + refreshExpiresIn + ", sessionExpiresIn=" + sessionExpiresIn
                + ", passwordChangeRequired=" + passwordChangeRequired + ", mfaRequired=" + mfaRequired
                + ", mfaSetupRequired=" + mfaSetupRequired + ", mfaToken=" + (mfaToken == null ? null : "***")
                + ", backupCodes=" + (backupCodes == null ? null : "***") + ", backupCodesLeft=" + backupCodesLeft + "]";
    }
}
