package az.millikart.auth.exception;

// Коды отказов входа и восстановления пароля — поле code ответа (Р-145). Экран переводит их на язык
// интерфейса: имя кода — контракт с фронтендом (frontend/src/app/utils/authError.ts), не переименовывать.
public enum AuthErrorCode {
    INVALID_CREDENTIALS,
    ACCOUNT_LOCKED,
    ACCOUNT_NOT_ACTIVE,
    INVALID_CODE,
    INVALID_RESET_LINK,
    PASSWORD_RECENTLY_USED,
    TOO_MANY_ATTEMPTS,
    INVALID_SIGN_IN_STEP,
    MFA_NOT_SET_UP
}
