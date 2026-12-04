package az.millikart.common.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

// Спецсимволы поиска экранируются: иначе «%» вернёт всю таблицу.
class SearchTermsTest {

    @Test
    void blankInput_isNoFilter() {
        assertNull(SearchTerms.normalize(null));
        assertNull(SearchTerms.normalize(""));
        assertNull(SearchTerms.normalize("  \t "));
    }

    @Test
    void input_isTrimmedAndCutTo100Characters() {
        assertEquals("shop", SearchTerms.normalize("  shop  "));
        assertEquals("a".repeat(100), SearchTerms.normalize(" " + "a".repeat(150)));
    }

    @Test
    void likeWildcards_becomeLiterals() {
        assertEquals("%100!%!_off%", SearchTerms.toLikePattern("100%_off"));
    }

    // '!' экранируется первым, иначе '%' снова станет шаблоном.
    @Test
    void theEscapeCharacterItself_isEscapedFirst() {
        assertEquals("%a!!b%", SearchTerms.toLikePattern("a!b"));
        assertEquals("%!!!%%", SearchTerms.toLikePattern("!%"));
    }

    // Регистр меняет только база: Java переводит «İ» иначе, и «İlham» не найдётся.
    @Test
    void theCaseIsLeftToTheDatabase() {
        assertEquals("%İlham%", SearchTerms.toLikePattern("İlham"));
        assertEquals("%INFO%", SearchTerms.toLikePattern("INFO"));
    }

    @Test
    void noTerm_isNoPattern() {
        assertNull(SearchTerms.toLikePattern(null));
    }
}
