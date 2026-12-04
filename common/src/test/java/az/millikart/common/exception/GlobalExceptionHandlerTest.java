package az.millikart.common.exception;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

// Каждое исключение получает свой HTTP-код: ловит, например, неизвестный исход платежа, ушедший в общий 500.
class GlobalExceptionHandlerTest {

    @RestController
    static class ThrowingController {

        RuntimeException next;

        @GetMapping("/boom")
        void boom() {
            throw next;
        }

        @PostMapping("/echo")
        Payload echo(@RequestBody Payload payload) {
            return payload;
        }

        final java.util.concurrent.atomic.AtomicInteger moneyMoved = new java.util.concurrent.atomic.AtomicInteger();

        @PostMapping("/refund")
        Payload refund() {
            moneyMoved.incrementAndGet();
            return new Payload(null, 1);
        }
    }

    record Payload(String password, Integer attempts) {
    }

    private final ThrowingController controller = new ThrowingController();
    private final MockMvc mockMvc = MockMvcBuilders.standaloneSetup(controller)
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

    private final Logger handlerLogger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
    private final ListAppender<ILoggingEvent> events = new ListAppender<>();

    @BeforeEach
    void captureLog() {
        events.start();
        handlerLogger.addAppender(events);
    }

    @AfterEach
    void releaseLog() {
        handlerLogger.detachAppender(events);
    }

    static Stream<Arguments> refusals() {
        return Stream.of(
                Arguments.of(new BusinessException("refused"), 400),
                Arguments.of(new UnauthorizedException("who are you"), 401),
                Arguments.of(new InvalidStateException("Access denied"), 403),
                Arguments.of(new ResourceNotFoundException("no such link"), 404),
                Arguments.of(new ConflictException("already exists"), 409),
                // Повтор безопасен, поэтому 409, а не 500.
                Arguments.of(new OptimisticLockingFailureException("stale"), 409),
                Arguments.of(new PessimisticLockingFailureException("locked"), 409),
                // Слишком длинное значение — 400, дубль и внешний ключ — 409.
                Arguments.of(dataIntegrity("22001"), 400),
                Arguments.of(dataIntegrity("23505"), 409),
                Arguments.of(dataIntegrity("23503"), 409),
                // Не 400: его прочтут как отказ, повторят и вернут деньги дважды.
                Arguments.of(new PaymentOutcomeUnknownException("Read timed out"), 502),
                Arguments.of(new IllegalStateException("bug"), 500));
    }

    // Ожидаемый отказ не пишется в лог как ERROR.
    @ParameterizedTest
    @MethodSource("refusals")
    void eachExceptionGetsItsStatus_andOnlyServerSideFailuresAreErrors(RuntimeException exception, int expected) throws Exception {
        controller.next = exception;

        mockMvc.perform(get("/boom"))
                .andExpect(status().is(expected))
                .andExpect(jsonPath("$.status").value(expected))
                .andExpect(jsonPath("$.path").value("/boom"));

        assertEquals(expected >= 500, !atLevel(Level.ERROR).isEmpty(),
                exception.getClass().getSimpleName() + " logged " + atLevel(Level.ERROR));
    }

    // Код отказа есть в ответе; если кода нет, нет и поля.
    @Test
    void aRefusalCode_reachesTheBody_andIsAbsentWithoutOne() throws Exception {
        controller.next = new BusinessException("INVALID_CODE", "Invalid code");
        mockMvc.perform(get("/boom"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_CODE"))
                .andExpect(jsonPath("$.message").value("Invalid code"))
                .andExpect(header().doesNotExist("Retry-After"));

        controller.next = new UnauthorizedException("INVALID_SIGN_IN_STEP", "Sign in again");
        mockMvc.perform(get("/boom"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_SIGN_IN_STEP"));

        controller.next = new BusinessException("refused");
        mockMvc.perform(get("/boom"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").doesNotExist());
    }

    // Срок блокировки экран берёт из Retry-After.
    @Test
    void aRefusalWithATerm_carriesRetryAfter_roundedUpToASecond() throws Exception {
        controller.next = new BusinessException("ACCOUNT_LOCKED", "locked", Duration.ofMinutes(12));
        mockMvc.perform(get("/boom"))
                .andExpect(status().isBadRequest())
                .andExpect(header().string("Retry-After", "720"))
                .andExpect(jsonPath("$.code").value("ACCOUNT_LOCKED"));

        controller.next = new BusinessException("ACCOUNT_LOCKED", "locked", Duration.ofMillis(10));
        mockMvc.perform(get("/boom")).andExpect(header().string("Retry-After", "1"));

        controller.next = new TooManyRequestsException("TOO_MANY_ATTEMPTS", "slow down", Duration.ofSeconds(30));
        mockMvc.perform(get("/boom"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "30"))
                .andExpect(jsonPath("$.code").value("TOO_MANY_ATTEMPTS"));
    }

    // По этому маркеру мониторинг находит неподтверждённые денежные операции.
    @Test
    void anUnknownPaymentOutcome_isLoggedWithTheMonitoringMarker() throws Exception {
        controller.next = new PaymentOutcomeUnknownException("Read timed out");

        mockMvc.perform(get("/boom"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.message").value(
                        "No confirmation received from the acquirer. Check the transaction status before retrying."));

        List<ILoggingEvent> errors = atLevel(Level.ERROR);
        assertEquals(1, errors.size(), String.valueOf(errors));
        assertTrue(errors.getFirst().getFormattedMessage().startsWith("PAYMENT_OUTCOME_UNKNOWN: GET /boom"),
                errors.getFirst().getFormattedMessage());
    }

    // Отказ базы не даёт 500, а текст драйвера с данными не попадает ни в ответ, ни в лог.
    @Test
    void aConstraintViolation_isAConflictWithoutTheDriverText() throws Exception {
        controller.next = new DataIntegrityViolationException("could not execute statement",
                new SQLException("ERROR: duplicate key value violates unique constraint \"users_username_key\" "
                        + "Detail: Key (username)=(leaked@example.com) already exists.", "23505"));

        mockMvc.perform(get("/boom"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("The request conflicts with existing data"));

        assertTrue(atLevel(Level.ERROR).isEmpty());
        List<ILoggingEvent> warnings = atLevel(Level.WARN);
        assertEquals(1, warnings.size(), String.valueOf(warnings));
        String logged = warnings.getFirst().getFormattedMessage();
        assertFalse(logged.contains("leaked@example.com"), logged);
        assertTrue(logged.contains("SQLState 23505"), logged);
        assertTrue(warnings.getFirst().getThrowableProxy() == null, "no stack trace for a client error");
    }

    // Клиент не принимает JSON — 406, а не 500: метод уже выполнен, и 500 звал бы повторить возврат.
    @Test
    void aClientThatAcceptsNoJson_getsNotAcceptable_afterTheMethodRan() throws Exception {
        mockMvc.perform(post("/refund").accept(MediaType.APPLICATION_PDF))
                .andExpect(status().isNotAcceptable())
                .andExpect(content().string(""));

        assertEquals(1, controller.moneyMoved.get());
        assertTrue(atLevel(Level.ERROR).isEmpty(), String.valueOf(atLevel(Level.ERROR)));
        List<ILoggingEvent> warnings = atLevel(Level.WARN);
        assertEquals(1, warnings.size(), String.valueOf(warnings));
        assertNull(warnings.getFirst().getThrowableProxy(), "no stack trace for a client error");
    }

    // Битое тело запроса — ошибка клиента, а не 500.
    @Test
    void aMalformedBody_isABadRequest() throws Exception {
        mockMvc.perform(post("/echo").contentType(MediaType.APPLICATION_JSON).content("{\"password\": "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Invalid request payload format or parameter value"));

        assertTrue(atLevel(Level.ERROR).isEmpty());
    }

    // Тело запроса не попадает в лог: сообщение Jackson может содержать пароль.
    @ParameterizedTest
    @ValueSource(strings = {"{\"password\": S3cretToken99}", "{\"attempts\": \"S3cretToken99\"}"})
    void aMalformedBody_neverReachesTheLog(String body) throws Exception {
        mockMvc.perform(post("/echo").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());

        List<ILoggingEvent> warnings = atLevel(Level.WARN);
        assertEquals(1, warnings.size(), String.valueOf(warnings));
        String logged = warnings.getFirst().getFormattedMessage();
        assertFalse(logged.contains("S3cretToken99"), logged);
        assertTrue(logged.startsWith("Unreadable request body in POST /echo: "), logged);
        assertTrue(logged.contains(" at line 1, column "), logged);
    }

    // Имя поля пишется в лог, только если оно простое.
    @Test
    void aValueOfTheWrongType_isLoggedWithItsFieldName() throws Exception {
        mockMvc.perform(post("/echo").contentType(MediaType.APPLICATION_JSON).content("{\"attempts\": \"many\"}"))
                .andExpect(status().isBadRequest());

        assertTrue(atLevel(Level.WARN).getFirst().getFormattedMessage().endsWith(", field attempts"),
                atLevel(Level.WARN).getFirst().getFormattedMessage());
    }

    private static DataIntegrityViolationException dataIntegrity(String sqlState) {
        return new DataIntegrityViolationException("could not execute statement",
                new SQLException("driver text", sqlState));
    }

    private List<ILoggingEvent> atLevel(Level level) {
        return events.list.stream().filter(event -> event.getLevel() == level).toList();
    }
}
