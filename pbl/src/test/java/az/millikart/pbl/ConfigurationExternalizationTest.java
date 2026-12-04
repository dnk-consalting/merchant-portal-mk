package az.millikart.pbl;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

// Адреса окружения нельзя писать в application.yaml: в проде деньги ушли бы тестовому эквайеру, а плательщик — на
// localhost.
class ConfigurationExternalizationTest {

    // Читаем файл с диска: из classpath мог бы подхватиться тестовый yaml.
    private static final Path PRODUCTION_YAML = Path.of("src", "main", "resources", "application.yaml");

    @Test
    void productionYaml_doesNotHardcodeTheAcquirerHost() throws IOException {
        String yaml = read();

        Assertions.assertFalse(yaml.contains("millikart.az"),
                "pbl/src/main/resources/application.yaml must not contain a MilliKart address: the acquirer "
                        + "addresses come from PROVIDER_GATEWAY_BASE_URL / PROVIDER_API_BASE_URL "
                        + "with no default");
    }

    @Test
    void productionYaml_doesNotHardcodeTheLocalBaseUrl() throws IOException {
        String yaml = read();

        Assertions.assertFalse(yaml.contains("localhost:8080"),
                "pbl/src/main/resources/application.yaml must not contain localhost:8080: pbl.base-url is "
                        + "handed to the acquirer as hppRedirectUrl and comes from PBL_BASE_URL with no "
                        + "default");
    }

    // Значение по умолчанию внутри ${...} — тот же адрес, зашитый в код, поэтому оно запрещено.
    @Test
    void productionYaml_readsTheThreeAddressesFromTheEnvironmentWithoutDefaults() throws IOException {
        String yaml = read();

        assertExactPlaceholder(yaml, "base-url", "PBL_BASE_URL");
        assertExactPlaceholder(yaml, "gateway-base-url", "PROVIDER_GATEWAY_BASE_URL");
        assertExactPlaceholder(yaml, "api-base-url", "PROVIDER_API_BASE_URL");
    }

    // Значений по умолчанию быть не должно: в чеки попало бы чужое название или выдуманный VÖEN.
    @Test
    void productionYaml_readsTheReceiptRequisitesFromTheEnvironmentWithoutDefaults() throws IOException {
        String yaml = read();

        assertExactPlaceholder(yaml, "provider-name", "RECEIPT_PROVIDER_NAME");
        assertExactPlaceholder(yaml, "provider-tax-id", "RECEIPT_PROVIDER_TAX_ID");
    }

    // Тестовый yaml заменяет боевой целиком, поэтому пути провайдера в них должны совпадать.
    @Test
    void testYaml_usesTheProductionProviderPaths() throws IOException {
        String production = read();
        String test = Files.readString(Path.of("src", "test", "resources", "application.yaml"), StandardCharsets.UTF_8);

        for (String key : new String[] {"create-order-path", "exec-tran-path", "get-order-path"}) {
            java.util.regex.Matcher fallback = Pattern.compile("(?m)^\\s*" + Pattern.quote(key)
                    + ":\\s*\"\\$\\{[A-Z_]+:(.+)}\"\\s*$").matcher(production);
            Assertions.assertTrue(fallback.find(), key + " has no default in the production yaml");
            java.util.regex.Matcher inTest = Pattern.compile("(?m)^\\s*" + Pattern.quote(key) + ":\\s*(\\S+)\\s*$")
                    .matcher(test);
            Assertions.assertTrue(inTest.find(), key + " is missing in the test yaml");
            Assertions.assertEquals(fallback.group(1), inTest.group(1), key);
        }
    }

    private static void assertExactPlaceholder(String yaml, String key, String variable) {
        Pattern exact = Pattern.compile("(?m)^\\s*" + Pattern.quote(key) + ":\\s*\\$\\{" + variable + "}\\s*$");
        Assertions.assertTrue(exact.matcher(yaml).find(),
                key + " must be exactly ${" + variable + "} — no default inside the placeholder");
    }

    private static String read() throws IOException {
        Assertions.assertTrue(Files.exists(PRODUCTION_YAML),
                "expected to run with the pbl module directory as the working directory; "
                        + PRODUCTION_YAML.toAbsolutePath() + " not found");
        return Files.readString(PRODUCTION_YAML, StandardCharsets.UTF_8);
    }
}
