package az.millikart.ecom;

import az.millikart.ecom.service.EcomStatusResolver;
import az.millikart.ecom.service.EcomStatusResolver.EcomStatus;
import java.math.BigDecimal;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

// Статус заказа: по данным провайдера, а по деньгам — только у DMS со списаниями и когда статус ничего не говорит.
class EcomStatusResolverTest {

    private static final BigDecimal HUNDRED = new BigDecimal("100.00");

    // FullyPaid — всегда успех, сумма не сверяется.
    @Test
    void fullyPaid_isSuccess_whateverTheMoneySays() {
        for (boolean dms : new boolean[] {false, true}) {
            for (boolean moneyMoved : new boolean[] {false, true}) {
                Assertions.assertEquals(EcomStatus.SUCCESS, EcomStatusResolver.resolve(
                        EcomStatus.SUCCESS, EcomStatus.PARTIALLY_PAID, dms, moneyMoved), dms + "/" + moneyMoved);
            }
        }
    }

    // SMS — только статус провайдера, даже когда деньги говорят другое.
    @Test
    void singleMessageOrder_takesTheProviderStatus() {
        Assertions.assertEquals(EcomStatus.FAILED,
                EcomStatusResolver.resolve(EcomStatus.FAILED, EcomStatus.REFUNDED, false, true));
    }

    // Заказ 175246 со стенда: DMS со списаниями читается по деньгам, а не по статусу провайдера.
    @Test
    void holdOrderWithClearedMoney_takesTheMoney() {
        Assertions.assertEquals(EcomStatus.REFUNDED,
                EcomStatusResolver.resolve(EcomStatus.FAILED, EcomStatus.REFUNDED, true, true));
        Assertions.assertEquals(EcomStatus.PARTIALLY_PAID,
                EcomStatusResolver.resolve(EcomStatus.AUTHORIZED, EcomStatus.PARTIALLY_PAID, true, true));
    }

    // Заказ 175378 со стенда: холд не списан, clearamt пуст — берётся статус провайдера.
    @Test
    void holdOrderWithoutClearedMoney_takesTheProviderStatus() {
        Assertions.assertEquals(EcomStatus.FAILED,
                EcomStatusResolver.resolve(EcomStatus.FAILED, EcomStatus.CANCELED, true, false));
    }

    // Preparing, пустой и незнакомый статус ничего не говорят — решают деньги, у SMS тоже.
    @Test
    void silentProviderStatus_fallsBackToTheMoney() {
        for (boolean dms : new boolean[] {false, true}) {
            Assertions.assertEquals(EcomStatus.CANCELED,
                    EcomStatusResolver.resolve(null, EcomStatus.CANCELED, dms, false), "dms " + dms);
        }
    }

    @Test
    void providerDictionary_mapsEveryFinalStatus() {
        Assertions.assertEquals(EcomStatus.SUCCESS, EcomStatusResolver.byProviderStatus("FullyPaid", "Preparing", false));
        Assertions.assertEquals(EcomStatus.PARTIALLY_PAID, EcomStatusResolver.byProviderStatus("PartPaid", "Preparing", false));
        Assertions.assertEquals(EcomStatus.REFUNDED, EcomStatusResolver.byProviderStatus("Refused", "Authorized", true));
        Assertions.assertEquals(EcomStatus.CANCELED, EcomStatusResolver.byProviderStatus("Cancelled", "Preparing", false));
        Assertions.assertEquals(EcomStatus.AUTHORIZED, EcomStatusResolver.byProviderStatus("Authorized", "Preparing", false));
        for (String failed : new String[] {"Rejected", "Declined", "Failed", "Expired"}) {
            Assertions.assertEquals(EcomStatus.FAILED, EcomStatusResolver.byProviderStatus(failed, "Preparing", false), failed);
        }
    }

    // PartPaid различаем по наличию возврата, а не по суммам.
    @Test
    void partPaidWithARefund_isPartiallyRefunded() {
        Assertions.assertEquals(EcomStatus.PARTIALLY_REFUNDED,
                EcomStatusResolver.byProviderStatus("PartPaid", "FullyPaid", true));
    }

    // Closed — не результат, он в предыдущем статусе. Closed после Authorized — провайдер снял несписанный холд.
    @Test
    void closedOrder_isReadByItsPreviousStatus() {
        Assertions.assertEquals(EcomStatus.SUCCESS, EcomStatusResolver.byProviderStatus("Closed", "FullyPaid", false));
        Assertions.assertEquals(EcomStatus.PARTIALLY_REFUNDED, EcomStatusResolver.byProviderStatus("Closed", "PartPaid", true));
        Assertions.assertEquals(EcomStatus.CANCELED, EcomStatusResolver.byProviderStatus("Closed", "Authorized", false));
        Assertions.assertNull(EcomStatusResolver.byProviderStatus("Closed", "Preparing", false));
        Assertions.assertNull(EcomStatusResolver.byProviderStatus("Closed", "Closed", false));
        Assertions.assertNull(EcomStatusResolver.byProviderStatus("Closed", null, false));
    }

    // Незнакомый статус — не отказ и не успех; регистр важен.
    @Test
    void unknownProviderStatus_saysNothing() {
        for (String status : new String[] {"Preparing", "fullypaid", " FullyPaid", "Chargeback", ""}) {
            Assertions.assertNull(EcomStatusResolver.byProviderStatus(status, "Preparing", false), status);
        }
        Assertions.assertNull(EcomStatusResolver.byProviderStatus(null, null, false));
    }

    @Test
    void noOperationsAtAll_isPending() {
        Assertions.assertEquals(EcomStatus.PENDING,
                EcomStatusResolver.byMoney(BigDecimal.ZERO, BigDecimal.ZERO, HUNDRED, false, false, "Preparing"));
    }

    // Ни одна операция не одобрена — это отказ.
    @Test
    void operationsButNoneApproved_isFailed() {
        Assertions.assertEquals(EcomStatus.FAILED,
                EcomStatusResolver.byMoney(BigDecimal.ZERO, BigDecimal.ZERO, HUNDRED, false, true, "Closed"));
    }

    @Test
    void approvedAuthorizationWithoutCapture_whileTheOrderIsAuthorized_isAuthorized() {
        Assertions.assertEquals(EcomStatus.AUTHORIZED,
                EcomStatusResolver.byMoney(BigDecimal.ZERO, BigDecimal.ZERO, HUNDRED, true, false, "Authorized"));
    }

    // Провайдер снял несписанный холд: это не успех и не отказ.
    @Test
    void approvedAuthorizationWithoutCapture_afterTheProviderClosedTheOrder_isCanceled() {
        Assertions.assertEquals(EcomStatus.CANCELED,
                EcomStatusResolver.byMoney(BigDecimal.ZERO, BigDecimal.ZERO, HUNDRED, true, false, "Closed"));
    }

    // Отмена холда может прийти с минусом, но возвращать нечего.
    @Test
    void releasedHoldCarryingAReturnedAmount_isCanceledNotRefunded() {
        Assertions.assertEquals(EcomStatus.CANCELED,
                EcomStatusResolver.byMoney(BigDecimal.ZERO, HUNDRED, HUNDRED, true, false, "Cancelled"));
    }

    // Отменённая покупка — отмена, а не возврат.
    @Test
    void purchaseReversedInFull_isCanceled() {
        Assertions.assertEquals(EcomStatus.CANCELED,
                EcomStatusResolver.byMoney(BigDecimal.ZERO, BigDecimal.ZERO, HUNDRED, true, false, "Cancelled"));
    }

    @Test
    void capturedMoney_isSuccess() {
        Assertions.assertEquals(EcomStatus.SUCCESS,
                EcomStatusResolver.byMoney(HUNDRED, BigDecimal.ZERO, HUNDRED, true, false, "FullyPaid"));
    }

    // Списано меньше суммы заказа — частичная оплата, а не успех.
    @Test
    void capturedLessThanTheOrder_isPartiallyPaid() {
        Assertions.assertEquals(EcomStatus.PARTIALLY_PAID,
                EcomStatusResolver.byMoney(BigDecimal.TEN, BigDecimal.ZERO, new BigDecimal("16"), true, false, "PartPaid"));
    }

    // Списано больше суммы заказа — это не недоплата.
    @Test
    void capturedBeyondTheOrder_isSuccess() {
        Assertions.assertEquals(EcomStatus.SUCCESS,
                EcomStatusResolver.byMoney(new BigDecimal("15"), BigDecimal.ZERO, BigDecimal.TEN, true, false, "Closed"));
    }

    // Возврат важнее недоплаты: списано 100 из 120 и возвращено 10.
    @Test
    void partlyPaidAndPartlyRefunded_isPartiallyRefunded() {
        Assertions.assertEquals(EcomStatus.PARTIALLY_REFUNDED,
                EcomStatusResolver.byMoney(new BigDecimal("100"), BigDecimal.TEN, new BigDecimal("120"), true, false, "Closed"));
    }

    @Test
    void unknownOrderAmount_isReadAsFullyPaid() {
        Assertions.assertEquals(EcomStatus.SUCCESS,
                EcomStatusResolver.byMoney(BigDecimal.TEN, BigDecimal.ZERO, null, true, false, "FullyPaid"));
    }

    @Test
    void partOfTheCapturedMoneyReturned_isPartiallyRefunded() {
        Assertions.assertEquals(EcomStatus.PARTIALLY_REFUNDED,
                EcomStatusResolver.byMoney(HUNDRED, new BigDecimal("40.00"), HUNDRED, true, false, "PartPaid"));
    }

    @Test
    void allOfTheCapturedMoneyReturned_isRefunded() {
        Assertions.assertEquals(EcomStatus.REFUNDED,
                EcomStatusResolver.byMoney(HUNDRED, new BigDecimal("100.00"), HUNDRED, true, false, "Refused"));
    }

    // Списали 500 из 1500 и вернули 500 — возврат полный: он сравнивается со списанным, а не с суммой заказа.
    @Test
    void refundIsMeasuredAgainstWhatWasCaptured_notAgainstTheOrder() {
        Assertions.assertEquals(EcomStatus.REFUNDED,
                EcomStatusResolver.byMoney(new BigDecimal("500.00"), new BigDecimal("500.00"), new BigDecimal("1500.00"), true, false, "Refused"));
    }

    // Возврат больше списанного — это полный возврат, а не частичный.
    @Test
    void refundLargerThanTheCapture_stillReadsAsRefunded() {
        Assertions.assertEquals(EcomStatus.REFUNDED,
                EcomStatusResolver.byMoney(HUNDRED, new BigDecimal("120.00"), HUNDRED, true, false, "Refused"));
    }

    @Test
    void nullAmounts_areReadAsZero() {
        Assertions.assertEquals(EcomStatus.PENDING,
                EcomStatusResolver.byMoney(null, null, null, false, false, null));
    }
}
