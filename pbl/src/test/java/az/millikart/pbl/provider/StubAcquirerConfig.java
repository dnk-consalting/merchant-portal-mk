package az.millikart.pbl.provider;

import az.millikart.txpg.AcquiringClient;
import az.millikart.txpg.StubAcquiringClient;
import org.mockito.AdditionalAnswers;
import org.mockito.Mockito;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

// Подключать только в тестах: в боевой сборке заглушка отвечала бы «оплачено», не спросив эквайера.
@TestConfiguration
public class StubAcquirerConfig {

    // Отвечает как заглушка, отдельный ответ меняют через doReturn. Мок сам не сбрасывается: нужен Mockito.reset.
    @Bean
    @Primary
    public AcquiringClient stubbedAcquiringClient() {
        return Mockito.mock(AcquiringClient.class, AdditionalAnswers.delegatesTo(new StubAcquiringClient()));
    }
}
