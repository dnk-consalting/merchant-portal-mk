package az.millikart.txpg;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.springframework.web.util.UriComponentsBuilder;

// Адреса и ответы эквайера писать только через urlForLog и withoutSecrets: в них бывает пароль заказа.
public final class ProviderPayloads {

    // Новый секретный ключ добавлять сюда.
    static final Set<String> SECRET_KEYS = Set.of("password");

    // Сам адрес не выводить: в нём может быть пароль.
    static final String UNPARSEABLE_URL = "<unparseable url>";

    private ProviderPayloads() {
    }

    // Параметры отрезаются целиком: среди них пароль заказа.
    public static String urlForLog(String url) {
        if (url == null || url.isEmpty()) {
            return url;
        }
        String bare;
        try {
            bare = UriComponentsBuilder.fromUriString(url)
                    .replaceQuery(null)
                    .toUriString();
        } catch (RuntimeException e) {
            return UNPARSEABLE_URL;
        }
        // replaceQuery не убирает «?» в нестандартных адресах и во фрагменте, поэтому дорезаем сами.
        int query = bare.indexOf('?');
        return query < 0 ? bare : bare.substring(0, query);
    }

    // Убирает только password верхнего уровня: глубже секретов нет. null остаётся null.
    public static Map<String, Object> withoutSecrets(Map<String, Object> payload) {
        if (payload == null) {
            return null;
        }
        Map<String, Object> copy = new LinkedHashMap<>(payload);
        for (String key : SECRET_KEYS) {
            copy.remove(key);
        }
        return copy;
    }

    // Принимать только строку или число: иначе мусор вроде "{a=1}" сошёл бы за подтверждение операции.
    public static String scalarText(Object value) {
        if (!(value instanceof String) && !(value instanceof Number)) {
            return null;
        }
        String text = String.valueOf(value);
        return text.isBlank() ? null : text;
    }
}
