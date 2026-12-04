package az.millikart.pbl;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import az.millikart.common.security.JwtProvider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import az.millikart.pbl.provider.StubAcquirerConfig;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

// Всё, что не объявлено публичным, требует входа. StubAcquirerConfig нужен только для общего контекста с другим
// классом.
@SpringBootTest
@AutoConfigureMockMvc
@Import(StubAcquirerConfig.class)
class SecurityBoundaryIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JwtProvider jwtProvider;

    private String headToken;

    @BeforeEach
    void setUp() {
        headToken = "Bearer " + jwtProvider.generateToken(
                "boundary-head", "boundary-head@test.com", "COMPANY_HEAD", "boundary-company");
    }

    // Даже несуществующий путь без токена — 401: ловит возврат к permitAll.
    @Test
    void unknownPath_withoutToken_returns401() throws Exception {
        mockMvc.perform(get("/some/unmapped/path"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.path").value("/some/unmapped/path"));
    }

    // С токеном — 404: пути действительно нет.
    @Test
    void unknownPath_withToken_returns404() throws Exception {
        mockMvc.perform(get("/some/unmapped/path").header(HttpHeaders.AUTHORIZATION, headToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
    }

    @Test
    void unknownPathUnderApiPrefix_withoutToken_returns401() throws Exception {
        mockMvc.perform(post("/api/v2/anything").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
    }

    // Actuator на основном порту проверяет ManagementPortIntegrationTest.

    @Test
    void swaggerUi_withFlagOff_returns404() throws Exception {
        mockMvc.perform(get("/swagger-ui.html").header(HttpHeaders.AUTHORIZATION, headToken))
                .andExpect(status().isNotFound());
    }

    @Test
    void apiDocs_withFlagOff_returns404() throws Exception {
        mockMvc.perform(get("/v3/api-docs").header(HttpHeaders.AUTHORIZATION, headToken))
                .andExpect(status().isNotFound());
    }

    @Test
    void apiDocs_withFlagOff_withoutToken_returns401() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void redirectPage_withoutToken_stillRenders() throws Exception {
        mockMvc.perform(get("/api/v1/payment-links/redirect/{tx}", UUID.randomUUID()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("unavailable")));
    }

    // Без токена открыт только адрес с одним сегментом: лишний сегмент не должен обходить проверку.
    @Test
    void openWithExtraPathSegment_withoutToken_returns401() throws Exception {
        mockMvc.perform(get("/api/v1/payment-links/a/b/open"))
                .andExpect(status().isUnauthorized());
    }

    // Сама страница ссылки и кнопка оплаты открыты без токена, даже если ссылки нет.
    @Test
    void openWithSingleSegment_withoutToken_isNotRejectedBySecurity() throws Exception {
        mockMvc.perform(post("/api/v1/payment-links/{id}/open", UUID.randomUUID()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message", containsString("Payment link")));
        mockMvc.perform(get("/api/v1/payment-links/{id}/open", UUID.randomUUID()))
                .andExpect(status().isNotFound())
                .andExpect(content().string(containsString("not available")));
    }

    // Отказ фильтра и отказ Spring Security должны выглядеть одинаково.
    @Test
    void errorResponseShape_isConsistent() throws Exception {
        // Отказ фильтра.
        JsonNode fromFilter = body(mockMvc.perform(get("/api/v1/payment-links"))
                .andExpect(status().isUnauthorized()));

        // Отказ Spring Security.
        JsonNode fromSecurity = body(mockMvc.perform(get("/some/unmapped/path"))
                .andExpect(status().isUnauthorized()));

        Assertions.assertEquals(List.of("timestamp", "status", "error", "message", "path"),
                fieldNames(fromFilter));
        Assertions.assertEquals(fieldNames(fromFilter), fieldNames(fromSecurity));

        Assertions.assertEquals(401, fromFilter.get("status").asInt());
        Assertions.assertEquals(401, fromSecurity.get("status").asInt());
        Assertions.assertEquals("Unauthorized", fromFilter.get("error").asText());
        Assertions.assertEquals("Unauthorized", fromSecurity.get("error").asText());
        Assertions.assertEquals(fromFilter.get("message").asText(), fromSecurity.get("message").asText());

        Assertions.assertEquals("/api/v1/payment-links", fromFilter.get("path").asText());
        Assertions.assertEquals("/some/unmapped/path", fromSecurity.get("path").asText());

        // Время в обоих ответах — текст, а не число.
        Assertions.assertTrue(fromFilter.get("timestamp").isTextual());
        Assertions.assertTrue(fromSecurity.get("timestamp").isTextual());
        Assertions.assertDoesNotThrow(() -> Instant.parse(fromFilter.get("timestamp").asText()));
        Assertions.assertDoesNotThrow(() -> Instant.parse(fromSecurity.get("timestamp").asText()));
    }

    private JsonNode body(ResultActions actions) throws Exception {
        return objectMapper.readTree(actions.andReturn().getResponse().getContentAsString());
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }
}
