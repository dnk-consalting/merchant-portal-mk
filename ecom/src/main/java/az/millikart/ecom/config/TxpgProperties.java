package az.millikart.ecom.config;

import java.time.Duration;
import java.time.ZoneId;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

// Схема в настройках: на стенде и в проде владелец таблиц может отличаться.
@Component
@ConfigurationProperties("ecom.txpg")
@Getter
@Setter
public class TxpgProperties {

    private String schema = "TXPG";

    private Duration queryTimeout = Duration.ofSeconds(30);

    private int fetchSize = 200;

    // Потолок периода: выписка за годы нагрузила бы базу, которая проводит платежи.
    private Duration maxWindow = Duration.ofDays(92);

    private int maxPageSize = 200;

    // Потолок просмотра при фильтре по статусу: иначе поиск редкого статуса прочитает весь период.
    private int statusScanLimit = 1000;

    // Шлюз хранит местное время без пояса. Ошибка здесь сдвинет период и время всех операций.
    private ZoneId zone = ZoneId.of("Asia/Baku");

    // Три опроса по 15 минут, чтобы короткий сбой провайдера не выключил наши терминалы.
    private int missingRunsBeforeDisable = 3;
}
