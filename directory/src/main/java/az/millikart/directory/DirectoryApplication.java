package az.millikart.directory;

import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

// scanBasePackages не ищет сущности и репозитории, поэтому сканы заданы явно. Свой пакет из списка не убирать: он
// заменяет умолчание.
@SpringBootApplication(scanBasePackages = "az.millikart")
@EnableScheduling
@EntityScan(basePackages = {"az.millikart.directory", "az.millikart.common.audit"})
@EnableJpaRepositories(basePackages = {"az.millikart.directory", "az.millikart.common.audit"})
public class DirectoryApplication {

    public static void main(String[] args) {
        SpringApplication.run(DirectoryApplication.class, args);
    }
}
