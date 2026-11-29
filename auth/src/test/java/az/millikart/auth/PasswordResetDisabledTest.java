package az.millikart.auth;

import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

// Выключенное восстановление пароля (Р-144, умолчание до настройки почты): функции нет — 404 на запрос и
// подтверждение, а форма входа по config не показывает ссылку. Контекст общий с тестами по умолчанию: и сброс,
// и второй фактор в нём выключены.
@SpringBootTest
@AutoConfigureMockMvc
class PasswordResetDisabledTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void aDisabledReset_answersNotFound_andTellsTheFormItIsOff() throws Exception {
        mockMvc.perform(get("/api/v1/auth/password-reset/config")).andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled", is(false)));
        mockMvc.perform(post("/api/v1/auth/password-reset/request").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"head@comp01.com\"}")).andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/auth/password-reset/confirm").contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"x\",\"newPassword\":\"BrandNewPassword456!\",\"code\":\"123456\"}"))
                .andExpect(status().isNotFound());
    }
}
