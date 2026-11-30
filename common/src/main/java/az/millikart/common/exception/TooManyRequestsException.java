package az.millikart.common.exception;

import lombok.Getter;

import java.time.Duration;

// HTTP 429 с Retry-After. Сообщение без счётчиков и порогов намеренно: клиенту нужно только retryAfter.
@Getter
public class TooManyRequestsException extends RuntimeException {

    private final String code;
    private final Duration retryAfter;

    public TooManyRequestsException(String message, Duration retryAfter) {
        this(null, message, retryAfter);
    }

    public TooManyRequestsException(String code, String message, Duration retryAfter) {
        super(message);
        this.code = code;
        this.retryAfter = retryAfter;
    }

}
