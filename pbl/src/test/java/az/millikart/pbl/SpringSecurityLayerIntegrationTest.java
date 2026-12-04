package az.millikart.pbl;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import az.millikart.common.security.JwtAuthFilter;
import az.millikart.common.security.JwtProvider;
import az.millikart.common.security.SecurityErrorResponder;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;

// Доступ закрывают два слоя. Фильтр здесь отключён, чтобы проверить Spring Security отдельно.
@SpringBootTest(properties = "spring.main.allow-bean-definition-overriding=true")
@AutoConfigureMockMvc
@Import(SpringSecurityLayerIntegrationTest.PassThroughFilterConfig.class)
class SpringSecurityLayerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtProvider jwtProvider;

    // Если тест упал, фильтр не отключён и остальные тесты класса ничего не доказывают.
    @Test
    void tokenFilterIsNeutralised_soEvenAValidTokenAuthenticatesNobody() throws Exception {
        String token = "Bearer " + jwtProvider.generateToken(
                "layer-admin", "layer-admin@test.com", "SYSTEM_ADMIN", null);

        mockMvc.perform(get("/api/v1/payment-links").header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isUnauthorized());
    }

    // 404 вместо 401 значит, что Spring Security пропускает всё подряд.
    @Test
    void unknownPath_isRejectedByspringSecurityAlone() throws Exception {
        mockMvc.perform(get("/some/unmapped/path"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.error").value("Unauthorized"))
                .andExpect(jsonPath("$.path").value("/some/unmapped/path"));
    }

    @Test
    void springdocPaths_areRejectedBySpringSecurityAlone() throws Exception {
        mockMvc.perform(get("/v3/api-docs")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/swagger-ui.html")).andExpect(status().isUnauthorized());
    }

    @Test
    void publicPaths_arePermittedBySpringSecurityAlone() throws Exception {
        // Запрос должен дойти до контроллера.
        mockMvc.perform(get("/api/v1/payment-links/redirect/{tx}", "00000000-0000-0000-0000-000000000000"))
                .andExpect(status().isOk());

        // Путь разрешён, но на основном порту по нему ничего нет.
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isNotFound());
    }

    @TestConfiguration
    static class PassThroughFilterConfig {

        // Имя бина должно совпадать с настоящим фильтром: иначе работали бы оба.
        @Bean("jwtAuthFilter")
        JwtAuthFilter jwtAuthFilter(JwtProvider jwtProvider, SecurityErrorResponder responder) {
            return new JwtAuthFilter(jwtProvider, responder, "", false, false) {
                @Override
                protected void doFilterInternal(HttpServletRequest request,
                                                HttpServletResponse response,
                                                FilterChain filterChain)
                        throws ServletException, IOException {
                    filterChain.doFilter(request, response);
                }
            };
        }
    }
}
