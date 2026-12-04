package az.millikart.common.exception;

import java.time.Duration;

// code — для перевода на экране, retryAfter — для заголовка Retry-After; оба необязательны.
public class BusinessException extends RuntimeException {

    private final String code;
    private final Duration retryAfter;

    public BusinessException(String message) {
        this(null, message, null);
    }

    public BusinessException(String code, String message) {
        this(code, message, null);
    }

    public BusinessException(String code, String message, Duration retryAfter) {
        super(message);
        this.code = code;
        this.retryAfter = retryAfter;
    }

    public String getCode() {
        return code;
    }

    public Duration getRetryAfter() {
        return retryAfter;
    }
}
