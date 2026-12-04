package az.millikart.pbl;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.scheduling.annotation.EnableScheduling;


// Указывать оба пакета: scanBasePackages не ищет сущности и репозитории, старт упадёт с Not a managed type.
@SpringBootApplication(scanBasePackages = "az.millikart")
@EntityScan(basePackages = {"az.millikart.pbl", "az.millikart.common.audit"})
@EnableJpaRepositories(basePackages = {"az.millikart.pbl", "az.millikart.common.audit"})
@EnableScheduling
public class PblApplication {


    public static void main(String[] args) {
        SpringApplication.run(PblApplication.class, args);
    }

}
