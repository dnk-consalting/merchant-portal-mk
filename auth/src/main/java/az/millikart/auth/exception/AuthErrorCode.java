package az.millikart.auth.exception;

// Имена кодов не менять: по ним фронтенд (authError.ts) переводит отказ.
public enum AuthErrorCode {
    INVALID_CREDENTIALS,
    ACCOUNT_LOCKED,
    ACCOUNT_NOT_ACTIVE,
    INVALID_CODE,
    INVALID_RESET_LINK,
    PASSWORD_RECENTLY_USED,
    TOO_MANY_ATTEMPTS,
    INVALID_SIGN_IN_STEP,
    MFA_NOT_SET_UP,
    // Отказ в токене клиенту внешнего API; экран его не видит.
    INVALID_CLIENT
}
