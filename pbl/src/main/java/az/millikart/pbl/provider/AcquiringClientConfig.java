package az.millikart.pbl.provider;

import az.millikart.txpg.TxpgAcquiringClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

// Бин объявлен здесь: сам txpg-client бинов не объявляет.
@Configuration
public class AcquiringClientConfig {

    // Значения по умолчанию в @Value не ставить: без ключа клиент молча ушёл бы на другой хост или путь.
    @Bean
    public TxpgAcquiringClient acquiringClient(
            RestClient restClient,
            @Value("${pbl.provider.api-base-url}") String apiBaseUrl,
            @Value("${pbl.provider.gateway-base-url}") String gatewayBaseUrl,
            @Value("${pbl.provider.create-order-path}") String createOrderPath,
            @Value("${pbl.provider.exec-tran-path}") String execTranPath,
            @Value("${pbl.provider.get-order-path}") String getOrderPath) {
        return new TxpgAcquiringClient(restClient, apiBaseUrl, gatewayBaseUrl, createOrderPath, execTranPath, getOrderPath);
    }
}
