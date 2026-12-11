package az.millikart.common.security;

import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

// Без токена закрыто всё, кроме PublicEndpoints; permitAll() не возвращать. Права проверяют сервисы.
@Configuration
@EnableWebSecurity
// @PreAuthorize нигде не используется, роли проверяют сервисы: вторым слоем защиты это не считать.
@EnableMethodSecurity(prePostEnabled = true)
public class SecurityConfig {

    private final JwtAuthFilter jwtAuthFilter;
    private final TraceIdFilter traceIdFilter;
    private final SecurityErrorResponder securityErrorResponder;

    // Пути springdoc открываем только при включённом флаге.
    private final boolean swaggerEnabled;

    public SecurityConfig(JwtAuthFilter jwtAuthFilter,
                          TraceIdFilter traceIdFilter,
                          SecurityErrorResponder securityErrorResponder,
                          @Value("${springdoc.api-docs.enabled:false}") boolean swaggerEnabled) {
        this.jwtAuthFilter = jwtAuthFilter;
        this.traceIdFilter = traceIdFilter;
        this.securityErrorResponder = securityErrorResponder;
        this.swaggerEnabled = swaggerEnabled;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                // CSRF не нужен: токен в заголовке, а не в куке.
                .csrf(AbstractHttpConfigurer::disable)
                // CORS выключен намеренно: фронтенд и API на одном домене. Включить — пустить чужие сайты.
                .cors(AbstractHttpConfigurer::disable)
                // Без STATELESS каждый запрос без токена создаёт HTTP-сессию.
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> {
                    // Внутренний переход на /error: без этого вместо ошибки уйдёт пустой 401. Прямой запрос /error
                    // требует токена.
                    auth.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll();
                    auth.requestMatchers(PublicEndpoints.PUBLIC_API).permitAll();
                    auth.requestMatchers(PublicEndpoints.INFRASTRUCTURE).permitAll();
                    if (swaggerEnabled) {
                        auth.requestMatchers(PublicEndpoints.SWAGGER).permitAll();
                    }
                    // Второй слой границы внешнего API: сверяет адрес после декодирования, как и маршрутизация.
                    auth.requestMatchers(ExternalApi.PATTERN).hasAuthority(ExternalApi.CLIENT_AUTHORITY);
                    auth.anyRequest().authenticated();
                })
                // Формат ошибки тот же, что у фильтра.
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint(securityErrorResponder)
                        .accessDeniedHandler(securityErrorResponder))
                .addFilterBefore(traceIdFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    // Меняется только в тестах (4). В проде 10, ниже не опускать.
    @Bean
    public PasswordEncoder passwordEncoder(@Value("${mp.security.bcrypt-strength:10}") int strength) {
        return new BCryptPasswordEncoder(strength);
    }
}
