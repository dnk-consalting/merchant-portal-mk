package az.millikart.common.security;

import az.millikart.common.dto.ErrorResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.stereotype.Component;

// Один формат отказа для фильтра и Spring Security. ObjectMapper — от приложения: иначе timestamp уйдёт числом.
@Component
public class SecurityErrorResponder implements AuthenticationEntryPoint, AccessDeniedHandler {

    private static final Logger log = LoggerFactory.getLogger(SecurityErrorResponder.class);

    // Текст как у JwtAuthFilter: не выдавать, какой слой отказал.
    static final String MISSING_CREDENTIALS_MESSAGE = "Missing or invalid Authorization header";

    private final ObjectMapper objectMapper;

    public SecurityErrorResponder(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public void commence(HttpServletRequest request,
                         HttpServletResponse response,
                         AuthenticationException authException) throws IOException {
        log.warn("Unauthenticated request rejected: {} {}", request.getMethod(), request.getRequestURI());
        writeUnauthorized(request, response, MISSING_CREDENTIALS_MESSAGE);
    }

    // 403, а не 401: пользователь вошёл, повторный вход не поможет.
    @Override
    public void handle(HttpServletRequest request,
                       HttpServletResponse response,
                       AccessDeniedException accessDeniedException) throws IOException {
        log.warn("Access denied: {} {}", request.getMethod(), request.getRequestURI());
        writeForbidden(request, response);
    }

    // Для JwtAuthFilter: тот же ответ, что у Spring Security, чтобы не выдавать, какой слой отказал.
    public void writeForbidden(HttpServletRequest request, HttpServletResponse response) throws IOException {
        write(request, response, HttpStatus.FORBIDDEN, "Access denied");
    }

    // Для JwtAuthFilter, чтобы его 401 был в том же формате.
    public void writeUnauthorized(HttpServletRequest request,
                                  HttpServletResponse response,
                                  String message) throws IOException {
        write(request, response, HttpStatus.UNAUTHORIZED, message);
    }

    private void write(HttpServletRequest request,
                       HttpServletResponse response,
                       HttpStatus status,
                       String message) throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write(objectMapper.writeValueAsString(new ErrorResponse(
                Instant.now(),
                status.value(),
                status.getReasonPhrase(),
                message,
                request.getRequestURI()
        )));
    }
}
