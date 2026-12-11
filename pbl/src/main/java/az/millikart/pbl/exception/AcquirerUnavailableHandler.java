package az.millikart.pbl.exception;

import az.millikart.common.dto.ErrorResponse;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

// Вызов не ушёл, деньги не двигались: 503, а не 500. Должен стоять раньше GlobalExceptionHandler, иначе тот ответит
// 500.
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class AcquirerUnavailableHandler {

    private static final Logger log = LoggerFactory.getLogger(AcquirerUnavailableHandler.class);

    @ExceptionHandler(CallNotPermittedException.class)
    public ResponseEntity<ErrorResponse> handleOpenCircuit(CallNotPermittedException ex, HttpServletRequest request) {
        log.warn("Refused {} {}: the circuit breaker to the acquirer is open", request.getMethod(), request.getRequestURI());
        HttpStatus status = HttpStatus.SERVICE_UNAVAILABLE;
        return ResponseEntity.status(status).body(new ErrorResponse(Instant.now(), status.value(), status.getReasonPhrase(),
                "The acquirer is temporarily unavailable; nothing was sent to it. Try again in a minute.",
                request.getRequestURI()));
    }

    @ExceptionHandler(AcquirerUnavailableException.class)
    public ResponseEntity<ErrorResponse> handleNoAnswer(AcquirerUnavailableException ex, HttpServletRequest request) {
        log.warn("Refused {} {}: the acquirer gave no answer to a status poll", request.getMethod(),
                request.getRequestURI());
        HttpStatus status = HttpStatus.SERVICE_UNAVAILABLE;
        return ResponseEntity.status(status).body(new ErrorResponse(Instant.now(), status.value(),
                status.getReasonPhrase(), ex.getMessage(), request.getRequestURI(), ex.getCode()));
    }
}
