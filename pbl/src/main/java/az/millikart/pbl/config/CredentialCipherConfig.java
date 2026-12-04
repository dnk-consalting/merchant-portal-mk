package az.millikart.pbl.config;

import az.millikart.common.security.CredentialCipher;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

// Бин здесь, а не в common: иначе сервисы без ключа шифрования не запустятся.
@Configuration
public class CredentialCipherConfig {

    @Bean
    public CredentialCipher credentialCipher(@Value("${mp.credentials.encryption-key}") String key) {
        return new CredentialCipher(key);
    }
}
