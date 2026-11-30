package az.millikart.common.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;

// code — устойчивый код отказа для перевода на экране (Р-145); у отказа без кода поля в ответе нет.
public record ErrorResponse(
        Instant timestamp,
        int status,
        String error,
        String message,
        String path,
        @JsonInclude(JsonInclude.Include.NON_NULL) String code
) {
    public ErrorResponse(Instant timestamp, int status, String error, String message, String path) {
        this(timestamp, status, error, message, path, null);
    }
}
