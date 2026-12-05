package az.millikart.common.search;


// Нормализация и экранирование поиска — только здесь. pg_trgm и полнотекстовый поиск не добавлять, пока нет измеренной
// проблемы.
public final class SearchTerms {

    // Указывать в ESCAPE у каждого LIKE. Не бэкслеш: в разных слоях его экранируют по-разному.
    public static final char LIKE_ESCAPE = '!';

    // Длинную строку обрезаем, а не отвергаем.
    private static final int MAX_LENGTH = 100;

    private SearchTerms() {
    }

    // Пустая строка — как будто поиска нет.
    public static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.length() > MAX_LENGTH ? trimmed.substring(0, MAX_LENGTH) : trimmed;
    }

    // Писать lower(колонка) LIKE lower(:pattern) ESCAPE '!': без ESCAPE «%» вернёт всю таблицу. Регистр меняет база, а
    // не Java: иначе не найдётся «İ». Сам «!» экранировать первым.
    public static String toLikePattern(String term) {
        if (term == null) {
            return null;
        }
        String escaped = term
                .replace("!", "!!")
                .replace("%", "!%")
                .replace("_", "!_");
        return "%" + escaped + "%";
    }
}
