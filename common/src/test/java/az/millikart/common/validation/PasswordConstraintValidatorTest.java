package az.millikart.common.validation;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

// Каждое правило пароля отдельно (PCI DSS 8.3.6): другие тесты проверяют только длину.
class PasswordConstraintValidatorTest {

    private final PasswordConstraintValidator validator = new PasswordConstraintValidator();

    @Test
    void aPasswordMeetingEveryRule_isAccepted() {
        assertTrue(validator.isValid("Abcdefghij1!", null));
    }

    // 12 символов — можно, 11 — отказ.
    @Test
    void twelveCharactersIsTheMinimum() {
        assertTrue(validator.isValid("Abcdefghi12!", null));
        assertFalse(validator.isValid("Abcdefghi1!", null));
    }

    // Длины хватает, не хватает одного вида символов.
    @ParameterizedTest
    @ValueSource(strings = {
            "ABCDEFGHIJ1!",   // нет строчной
            "abcdefghij1!",   // нет заглавной
            "Abcdefghijk!",   // нет цифры
            "Abcdefghijk1"    // нет спецсимвола
    })
    void aPasswordMissingOneCharacterClass_isRefused(String password) {
        assertFalse(validator.isValid(password, null), password);
    }

    // Спецсимволы те же, что в utils/password.ts фронтенда.
    @ParameterizedTest
    @ValueSource(strings = {"!", "@", "#", "$", "%", "^", "&", "*", "(", ")", "_", "+", "-", "=", "[", "]",
            "{", "}", ";", "'", ":", "\"", "\\", "|", ",", ".", "<", ">", "/", "?"})
    void everyListedSpecialCharacter_counts(String special) {
        assertTrue(validator.isValid("Abcdefghij1" + special, null), special);
    }

    // Пустой пароль пропускается: в правке пользователя он значит «не менять».
    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void nullAndBlank_areLeftToTheRequiredCheck(String blank) {
        assertTrue(validator.isValid(null, null));
        assertTrue(validator.isValid(blank, null), "'" + blank + "'");
    }
}
