package az.millikart.pbl;

import az.millikart.pbl.config.ReceiptRequisites;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

// Реквизиты обязаны быть на каждом чеке, поэтому без них сервис не должен запускаться.
class ReceiptRequisitesTest {

    @Test
    void validRequisites_areKeptWithoutSurroundingSpaces() {
        ReceiptRequisites requisites = new ReceiptRequisites(" MilliKart LLC ", "1234567890");
        Assertions.assertEquals("MilliKart LLC", requisites.providerName());
        Assertions.assertEquals("1234567890", requisites.providerTaxId());
    }

    @Test
    void blankProviderName_stopsTheService() {
        IllegalStateException e = Assertions.assertThrows(IllegalStateException.class,
                () -> new ReceiptRequisites(" ", "1234567890"));
        Assertions.assertTrue(e.getMessage().contains("RECEIPT_PROVIDER_NAME"));
    }

    @Test
    void taxIdThatIsNotTenDigits_stopsTheService() {
        for (String taxId : new String[] {null, "", "123456789", "12345678901", "12345678ab", " 1234567890"}) {
            IllegalStateException e = Assertions.assertThrows(IllegalStateException.class,
                    () -> new ReceiptRequisites("MilliKart LLC", taxId), String.valueOf(taxId));
            Assertions.assertTrue(e.getMessage().contains("RECEIPT_PROVIDER_TAX_ID"));
        }
    }
}
