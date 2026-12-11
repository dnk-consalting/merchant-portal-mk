package az.millikart.pbl.dto;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

// От маски карты во внешний API уходят только последние 4 цифры.
class ExternalPaymentResponseTest {

    @Test
    void aMask_givesItsLastFourDigits() {
        assertEquals("3689", ExternalPaymentResponse.lastFour("426863******3689"));
        assertEquals("3689", ExternalPaymentResponse.lastFour("*3689"));
        assertEquals("3689", ExternalPaymentResponse.lastFour("4268630000003689"));
    }

    // Маска не той формы — пусто: остальные цифры наружу не уходят ни в каком виде.
    @ParameterizedTest
    @ValueSource(strings = {"", "426863******", "426863******36", "3689 ", "VISA", "426863******36x9"})
    void aMaskOfAnotherForm_givesNothing(String mask) {
        assertNull(ExternalPaymentResponse.lastFour(mask), mask);
    }

    @Test
    void noMask_givesNothing() {
        assertNull(ExternalPaymentResponse.lastFour(null));
    }
}
