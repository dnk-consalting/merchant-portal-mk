package az.millikart.pbl;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import az.millikart.pbl.provider.ProviderOrderDetails;
import az.millikart.pbl.provider.ProviderOrderDetails.TransactionFacts;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

// Ответы эквайера взяты из контракта.
class ProviderOrderDetailsTest {

    private static final String MASKED_CARD = "426863******3689";

    private static final String RRN = "629677123123123123";
    private static final String APPROVAL_CODE = "629677";

    private ListAppender<ILoggingEvent> logEvents;
    private Level previousLevel;

    @BeforeEach
    void captureLogs() {
        logEvents = new ListAppender<>();
        logEvents.start();
        previousLevel = detailsLogger().getLevel();
        detailsLogger().setLevel(Level.DEBUG);
        detailsLogger().addAppender(logEvents);
    }

    @AfterEach
    void releaseLogs() {
        detailsLogger().detachAppender(logEvents);
        detailsLogger().setLevel(previousLevel);
    }

    // Ошибочное «холд снят» пометило бы оплаченный платёж неуспешным, поэтому при любом сомнении ответ «нет».
    @Test
    void releasedAuthorization_isOnlyClosedAfterAuthorizedWithNothingCleared() {
        assertTrue(ProviderOrderDetails.isReleasedAuthorization(order("Closed", "Authorized", List.of(tran("0")))));
        assertTrue(ProviderOrderDetails.isReleasedAuthorization(order("Closed", "Authorized", List.of(tran(0), tran("0.00")))));

        assertFalse(ProviderOrderDetails.isReleasedAuthorization(order("Closed", "Authorized", List.of(tran("0"), tran("100.00")))),
                "money was cleared: the payment is not a released hold");
        assertFalse(ProviderOrderDetails.isReleasedAuthorization(order("Closed", "FullyPaid", List.of(tran("0")))));
        assertFalse(ProviderOrderDetails.isReleasedAuthorization(order("Closed", null, List.of(tran("0")))));
        assertFalse(ProviderOrderDetails.isReleasedAuthorization(order("Authorized", "Preparing", List.of(tran("0")))));
        assertFalse(ProviderOrderDetails.isReleasedAuthorization(order("Closed", "Authorized", List.of())));
        assertFalse(ProviderOrderDetails.isReleasedAuthorization(order("Closed", "Authorized", null)));
        assertFalse(ProviderOrderDetails.isReleasedAuthorization(order("Closed", "Authorized", List.of(tran(null)))),
                "a record without clearAmount says nothing about the money");
        assertFalse(ProviderOrderDetails.isReleasedAuthorization(order("Closed", "Authorized", List.of(tran("n/a")))));
        assertFalse(ProviderOrderDetails.isReleasedAuthorization(null));
    }

    // На чек идут только последние 4 цифры карты: страница открыта всем. Маску непривычного вида не показываем.
    @Test
    void receiptFacts_carryBrandLastFourRrnApprovalAndTime() {
        ProviderOrderDetails.ReceiptFacts facts = ProviderOrderDetails.receiptFacts(fullOrder());
        assertEquals("Visa", facts.cardBrand());
        assertEquals("3689", facts.cardLastFour());
        assertEquals(RRN, facts.rrn());
        assertEquals(APPROVAL_CODE, facts.approvalCode());
        assertEquals("2023-03-14 10:30:39", facts.operationTime());

        Map<String, Object> oddMask = fullOrder();
        oddMask.put("srcToken", Map.of("displayName", "4268****36XX"));
        assertNull(ProviderOrderDetails.receiptFacts(oddMask).cardLastFour());
        assertNull(ProviderOrderDetails.receiptFacts(oddMask).cardBrand());

        assertEquals(new ProviderOrderDetails.ReceiptFacts(null, null, null, null, null),
                ProviderOrderDetails.receiptFacts(null));
    }

    // Карта отправлена, если у заказа есть хотя бы одна операция.
    @Test
    void cardOperation_isAnyRecordInTrans() {
        assertTrue(ProviderOrderDetails.hasCardOperation(order("Rejected", "Preparing", List.of(tran(null)))));
        assertTrue(ProviderOrderDetails.hasCardOperation(order("FullyPaid", "Preparing", List.of(tran("100.00")))));

        assertFalse(ProviderOrderDetails.hasCardOperation(order("Preparing", null, List.of())));
        assertFalse(ProviderOrderDetails.hasCardOperation(order("Expired", "Preparing", null)));
        Map<String, Object> malformed = order("Rejected", "Preparing", null);
        malformed.put("trans", "not-a-list");
        assertFalse(ProviderOrderDetails.hasCardOperation(malformed));
        assertFalse(ProviderOrderDetails.hasCardOperation(null));
    }

    // От этой суммы зависит, сколько можно вернуть. Холд и неуспешные операции в неё не входят.
    @Test
    void capturedAmount_isTheSumOfSuccessfulCharges() {
        assertEquals(new BigDecimal("5.00"), ProviderOrderDetails.capturedAmount(fullOrder()).orElseThrow());
        assertEquals(new BigDecimal("500.00"), ProviderOrderDetails.capturedAmount(
                dmsOrder(500, charge("Auth", 0), charge("Clearing", 500))).orElseThrow());
        assertEquals(new BigDecimal("500.00"), ProviderOrderDetails.capturedAmount(
                dmsOrder(null, charge("Auth", "0.00"), charge("Clearing", "300.00"), charge("Clearing", "200.00")))
                .orElseThrow(), "multi-clearing: every capture counts");

        Map<String, Object> declined = charge("Clearing", 700);
        declined.put("billingStatus", "Declined");
        Map<String, Object> unconfirmed = charge("Clearing", 700);
        unconfirmed.remove("ridByPmo");
        assertEquals(new BigDecimal("500.00"), ProviderOrderDetails.capturedAmount(
                dmsOrder(500, charge("Auth", 0), declined, unconfirmed, charge("Clearing", 500))).orElseThrow(),
                "an operation that did not go through moved no money");
    }

    // Неверная сумма позволит вернуть лишнее, поэтому при любом сомнении она неизвестна и возврат закрыт.
    @Test
    void capturedAmount_anyDoubtIsUnknown() {
        assertTrue(ProviderOrderDetails.capturedAmount(null).isEmpty());
        assertTrue(ProviderOrderDetails.capturedAmount(orderDetailLevel2()).isEmpty(), "no trans[] at all");
        assertTrue(ProviderOrderDetails.capturedAmount(dmsOrder(null)).isEmpty());
        assertTrue(ProviderOrderDetails.capturedAmount(dmsOrder(null, charge("Auth", 0))).isEmpty(),
                "a hold alone captured nothing");

        assertTrue(ProviderOrderDetails.capturedAmount(dmsOrder(null, charge("Clearing", 500), charge("Clearing", -100)))
                .isEmpty(), "a refund or reversal in the history");
        Map<String, Object> reversal = charge("Auth", 0);
        reversal.put("isReversal", true);
        assertTrue(ProviderOrderDetails.capturedAmount(dmsOrder(null, reversal, charge("Clearing", 500))).isEmpty());

        Map<String, Object> noAmount = charge("Clearing", 500);
        noAmount.remove("clearAmount");
        assertTrue(ProviderOrderDetails.capturedAmount(dmsOrder(null, noAmount)).isEmpty());
        assertTrue(ProviderOrderDetails.capturedAmount(dmsOrder(null, charge("Clearing", "n/a"))).isEmpty());
        assertTrue(ProviderOrderDetails.capturedAmount(orderWithTrans(contractPurchase(), "garbage")).isEmpty());
        assertTrue(ProviderOrderDetails.capturedAmount(dmsOrder(null, charge("Clearing", "500.005"))).isEmpty());

        assertTrue(ProviderOrderDetails.capturedAmount(dmsOrder(1500, charge("Clearing", 500))).isEmpty(),
                "the order total disagrees with the history");
        assertTrue(ProviderOrderDetails.capturedAmount(dmsOrder("n/a", charge("Clearing", 500))).isEmpty());
    }

    // clearedChargeAmount — списано по заказу всего, null — поля нет.
    private static Map<String, Object> dmsOrder(Object clearedChargeAmount, Map<?, ?>... trans) {
        Map<String, Object> order = fullOrder();
        order.put("trans", Arrays.asList((Object[]) trans));
        order.remove("clearedChargeAmount");
        if (clearedChargeAmount != null) {
            order.put("clearedChargeAmount", clearedChargeAmount);
        }
        return order;
    }

    private static Map<String, Object> charge(String phase, Object clearAmount) {
        Map<String, Object> tran = contractPurchase();
        tran.put("phase", phase);
        tran.put("clearAmount", clearAmount);
        return tran;
    }

    private static Map<String, Object> order(String status, String prevStatus, List<Map<String, Object>> trans) {
        Map<String, Object> order = new LinkedHashMap<>();
        order.put("status", status);
        order.put("prevStatus", prevStatus);
        if (trans != null) {
            order.put("trans", trans);
        }
        return order;
    }

    private static Map<String, Object> tran(Object clearAmount) {
        Map<String, Object> tran = new LinkedHashMap<>();
        tran.put("description", "Purchase");
        if (clearAmount != null) {
            tran.put("clearAmount", clearAmount);
        }
        return tran;
    }

    @Test
    void fullResponse_yieldsAllThreeFacts() {
        TransactionFacts facts = ProviderOrderDetails.read(fullOrder());

        assertEquals(new TransactionFacts(MASKED_CARD, RRN, APPROVAL_CODE), facts);
    }

    @Test
    void orderDetailLevelOnly_readsRrnAndApprovalCodeFromLastTran() {
        Map<String, Object> order = orderDetailLevel2();
        assertFalse(order.containsKey("trans"), "the fixture must mirror §5.8.3: no trans[]");

        TransactionFacts facts = ProviderOrderDetails.read(order);

        assertEquals(RRN, facts.rrn());
        assertEquals(APPROVAL_CODE, facts.approvalCode());
        assertNull(facts.maskedCard(), "§5.8.3 carries no srcToken");
    }

    @Test
    void purchaseAndRefund_identifiersComeFromThePurchase() {
        Map<String, Object> order = orderWithTrans(
                record("Purchase", false, "2023-03-14 10:30:39", RRN, APPROVAL_CODE),
                record("Refund", false, "2023-03-15 09:00:00", "999999000000000001", "111111"));

        TransactionFacts facts = ProviderOrderDetails.read(order);

        assertEquals(RRN, facts.rrn());
        assertEquals(APPROVAL_CODE, facts.approvalCode());
    }

    @Test
    void purchaseAndVoid_identifiersComeFromThePurchase() {
        Map<String, Object> order = orderWithTrans(
                record("Purchase - Void", false, "2023-03-14 10:35:00", "999999000000000002", "222222"),
                record("Purchase", false, "2023-03-14 10:30:39", RRN, APPROVAL_CODE));

        TransactionFacts facts = ProviderOrderDetails.read(order);

        assertEquals(RRN, facts.rrn());
        assertEquals(APPROVAL_CODE, facts.approvalCode());
    }

    // Отменённая запись пропускается, даже если по описанию это покупка.
    @Test
    void reversalFlag_isSkipped() {
        Map<String, Object> order = orderWithTrans(
                record("Purchase", true, "2023-03-14 10:29:00", "999999000000000003", "333333"),
                record("Purchase", false, "2023-03-14 10:30:39", RRN, APPROVAL_CODE));

        TransactionFacts facts = ProviderOrderDetails.read(order);

        assertEquals(RRN, facts.rrn());
        assertEquals(APPROVAL_CODE, facts.approvalCode());
    }

    // Порядок в списке не важен: берём самую раннюю покупку.
    @Test
    void twoPurchases_theEarliestByRegTimeWins() {
        Map<String, Object> order = orderWithTrans(
                record("Purchase", false, "2023-03-14 11:00:00", "999999000000000004", "444444"),
                record("Purchase", false, "2023-03-14 10:30:39", RRN, APPROVAL_CODE),
                record("Purchase", false, "2023-03-14 10:45:00", "999999000000000005", "555555"));

        TransactionFacts facts = ProviderOrderDetails.read(order);

        assertEquals(RRN, facts.rrn());
        assertEquals(APPROVAL_CODE, facts.approvalCode());
    }

    // У DMS записи могут быть без описания: берём самую раннюю неотменённую.
    @Test
    void recordsWithoutDescription_theEarliestNonReversalWins() {
        Map<String, Object> order = orderWithTrans(
                record(null, true, "2023-03-14 10:00:00", "999999000000000006", "666666"),
                record(null, false, "2023-03-14 10:40:00", "999999000000000007", "777777"),
                record(null, false, "2023-03-14 10:30:39", RRN, APPROVAL_CODE));

        TransactionFacts facts = ProviderOrderDetails.read(order);

        assertEquals(RRN, facts.rrn());
        assertEquals(APPROVAL_CODE, facts.approvalCode());
    }

    @Test
    void onlyRefundsAndReversals_yieldsNoIdentifiers() {
        Map<String, Object> order = orderWithTrans(
                record("Refund", false, "2023-03-15 09:00:00", "999999000000000008", "888888"),
                record("Purchase - Void", true, "2023-03-14 10:35:00", "999999000000000009", "999999"));

        TransactionFacts facts = assertDoesNotThrow(() -> ProviderOrderDetails.read(order));

        assertNull(facts.rrn());
        assertNull(facts.approvalCode());
        assertEquals(MASKED_CARD, facts.maskedCard(), "the card is still known");
    }

    @Test
    void neitherTransNorLastTran_yieldsNoIdentifiers() {
        Map<String, Object> order = new LinkedHashMap<>();
        order.put("id", 11338);
        order.put("status", "Preparing");
        order.put("srcToken", contractSrcToken());

        TransactionFacts facts = ProviderOrderDetails.read(order);

        assertEquals(new TransactionFacts(MASKED_CARD, null, null), facts);
    }

    @Test
    void lastTranThatIsARefund_isNotTheSource() {
        Map<String, Object> order = orderDetailLevel2();
        order.put("lastTran", record("Refund", false, "2023-03-15 09:00:00", "999999000000000010", "101010"));

        TransactionFacts facts = ProviderOrderDetails.read(order);

        assertNull(facts.rrn());
        assertNull(facts.approvalCode());
    }

    @Test
    void noSrcToken_onlyTheMaskIsEmpty() {
        Map<String, Object> order = fullOrder();
        order.remove("srcToken");

        TransactionFacts facts = ProviderOrderDetails.read(order);

        assertEquals(new TransactionFacts(null, RRN, APPROVAL_CODE), facts);
    }

    @Test
    void srcTokenWithoutDisplayName_maskIsEmpty() {
        Map<String, Object> order = fullOrder();
        Map<String, Object> srcToken = contractSrcToken();
        srcToken.remove("displayName");
        order.put("srcToken", srcToken);

        TransactionFacts facts = ProviderOrderDetails.read(order);

        assertNull(facts.maskedCard());
        assertEquals(RRN, facts.rrn());
    }

    // Маску отдаём как пришла: последние четыре цифры выделяет экран.
    @Test
    void mask_isNotReformatted() {
        assertEquals("426863******3689", ProviderOrderDetails.read(fullOrder()).maskedCard());
    }

    @Test
    void rrnAsNumber_isReturnedAsText() {
        Map<String, Object> order = orderWithTrans(record("Purchase", false, "2023-03-14 10:30:39", 629677123123123123L, APPROVAL_CODE));

        assertEquals("629677123123123123", ProviderOrderDetails.read(order).rrn());
    }

    // Объект вместо RRN — «нет значения»: мерчант не должен видеть на экране "{...}".
    @Test
    void rrnAsObject_isEmpty() {
        Map<String, Object> order = orderWithTrans(record("Purchase", false, "2023-03-14 10:30:39", Map.of("id", "x"), APPROVAL_CODE));

        TransactionFacts facts = ProviderOrderDetails.read(order);

        assertNull(facts.rrn());
        assertEquals(APPROVAL_CODE, facts.approvalCode(), "the other field of the same record is unaffected");
    }

    @Test
    void blankApprovalCode_isEmpty() {
        Map<String, Object> order = orderWithTrans(record("Purchase", false, "2023-03-14 10:30:39", RRN, "   "));

        assertNull(ProviderOrderDetails.read(order).approvalCode());
    }

    @Test
    void malformedPayloads_yieldEmptyFactsWithoutThrowing() {
        assertEquals(new TransactionFacts(null, null, null), assertDoesNotThrow(() -> ProviderOrderDetails.read(null)));

        Map<String, Object> transIsAString = new LinkedHashMap<>();
        transIsAString.put("trans", "Purchase");
        assertEquals(new TransactionFacts(null, null, null), assertDoesNotThrow(() -> ProviderOrderDetails.read(transIsAString)));

        Map<String, Object> transIsAMap = new LinkedHashMap<>();
        transIsAMap.put("trans", contractPurchase());
        assertEquals(new TransactionFacts(null, null, null), assertDoesNotThrow(() -> ProviderOrderDetails.read(transIsAMap)));

        Map<String, Object> elementsAreNotMaps = orderWithTrans("Purchase", 7, null, List.of("rrn"));
        assertEquals(new TransactionFacts(MASKED_CARD, null, null), assertDoesNotThrow(() -> ProviderOrderDetails.read(elementsAreNotMaps)));

        Map<String, Object> srcTokenIsAString = fullOrder();
        srcTokenIsAString.put("srcToken", MASKED_CARD);
        assertEquals(new TransactionFacts(null, RRN, APPROVAL_CODE), assertDoesNotThrow(() -> ProviderOrderDetails.read(srcTokenIsAString)));

        Map<String, Object> lastTranIsAList = new LinkedHashMap<>();
        lastTranIsAList.put("lastTran", List.of(contractPurchase()));
        assertEquals(new TransactionFacts(null, null, null), assertDoesNotThrow(() -> ProviderOrderDetails.read(lastTranIsAList)));
    }

    @Test
    void nonMapElements_areSkippedNotFatal() {
        Map<String, Object> order = orderWithTrans("Purchase", 7, null, List.of("rrn"),
                record("Purchase", false, "2023-03-14 10:30:39", RRN, APPROVAL_CODE));

        TransactionFacts facts = assertDoesNotThrow(() -> ProviderOrderDetails.read(order));

        assertEquals(RRN, facts.rrn());
        assertEquals(APPROVAL_CODE, facts.approvalCode());
    }

    // Строка "true" тоже значит отмену, непонятное значение — нет.
    @Test
    void reversalFlag_asStringOrGarbage() {
        Map<String, Object> flagIsAString = record("Purchase", false, "2023-03-14 10:29:00", "999999000000000011", "111000");
        flagIsAString.put("isReversal", "true");
        Map<String, Object> flagIsGarbage = record("Purchase", false, "2023-03-14 10:30:39", RRN, APPROVAL_CODE);
        flagIsGarbage.put("isReversal", Map.of());

        TransactionFacts facts = assertDoesNotThrow(() -> ProviderOrderDetails.read(orderWithTrans(flagIsAString, flagIsGarbage)));

        assertEquals(RRN, facts.rrn());
        assertEquals(APPROVAL_CODE, facts.approvalCode());
    }

    // Запись со временем важнее записи без него.
    @Test
    void regTimeMissingOrOdd_doesNotThrow() {
        Map<String, Object> noRegTime = record("Purchase", false, null, "999999000000000012", "121212");
        Map<String, Object> oddRegTime = record("Purchase", false, "yesterday", "999999000000000013", "131313");
        Map<String, Object> properRegTime = record("Purchase", false, "2023-03-14 10:30:39", RRN, APPROVAL_CODE);

        TransactionFacts facts = assertDoesNotThrow(() -> ProviderOrderDetails.read(orderWithTrans(noRegTime, oddRegTime, properRegTime)));

        assertEquals(RRN, facts.rrn(), "'2023-…' sorts before 'yesterday' and before no value at all");
    }

    // В этой строке лога не должно быть пароля заказа.
    @Test
    void nothingFound_logsWhatThePayloadHadWithoutThePassword() {
        Map<String, Object> order = orderWithTrans(
                record("Refund", false, "2023-03-15 09:00:00", "999999000000000008", "888888"));
        order.put("password", "1h1pq153fk8xk");
        Map<String, Object> lastTran = record("Refund", false, "2023-03-15 09:00:00", "999999000000000008", "888888");
        lastTran.put("password", "should-not-be-there-but-is-stripped-anyway");
        order.put("lastTran", lastTran);

        ProviderOrderDetails.read(order);

        List<String> debugLines = logEvents.list.stream()
                .filter(event -> event.getLevel() == Level.DEBUG)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
        assertEquals(1, debugLines.size(), "exactly one DEBUG line: " + debugLines);
        String line = debugLines.getFirst();
        assertTrue(line.contains("11338"), "names the order: " + line);
        assertTrue(line.contains("Refund"), "says what was there: " + line);
        assertFalse(line.contains("1h1pq153fk8xk"), "no password: " + line);
        assertFalse(line.contains("should-not-be-there"), "no password, even nested: " + line);
    }

    // При чтении списка лог должен молчать.
    @Test
    void found_logsNothing() {
        ProviderOrderDetails.read(fullOrder());

        assertTrue(logEvents.list.isEmpty(), "got: " + logEvents.list);
    }

    // Оплаченный заказ из контракта. Пароль оставлен намеренно: он есть и в настоящем ответе.
    private static Map<String, Object> fullOrder() {
        Map<String, Object> order = new LinkedHashMap<>();
        order.put("id", 11338);
        order.put("hppUrl", "https://test.millikart.az:8004");
        order.put("password", "1h1pq153fk8xk");
        order.put("status", "FullyPaid");
        order.put("ridByMerchant", "123123871283618376123");
        order.put("prevStatus", "Preparing");
        order.put("lastStatusLogin", "Admin");
        order.put("amount", 5);
        order.put("currency", "AZN");
        order.put("createTime", "2023-03-14 10:31:23");
        order.put("storedTokens", List.of(Map.of("id", 9217)));
        order.put("trans", new ArrayList<>(List.of(contractPurchase())));
        order.put("cvv2AuthStatus", "Provided");
        order.put("authorizedChargeAmount", 5);
        order.put("clearedChargeAmount", 5);
        order.put("clearedRefundAmount", 0);
        order.put("description", " test order");
        order.put("language", "en");
        order.put("srcToken", contractSrcToken());
        order.put("custAttrs", List.of(
                Map.of("rid", "PrevStatus", "valAsStr", "Preparing"),
                Map.of("rid", "PmoResultCode", "valAsStr", "Approved")));
        return order;
    }

    // Здесь только lastTran: нет ни trans[], ни srcToken.
    private static Map<String, Object> orderDetailLevel2() {
        Map<String, Object> order = new LinkedHashMap<>();
        order.put("id", 11338);
        order.put("hppUrl", "https://test.millikart.az:8004");
        order.put("password", "1h1pq153fk8xk");
        order.put("status", "FullyPaid");
        order.put("ridByMerchant", "123123871283618376123");
        order.put("prevStatus", "Preparing");
        order.put("amount", 5);
        order.put("currency", "AZN");
        order.put("createTime", "2023-03-14 10:31:23");
        order.put("lastTran", contractPurchase());
        order.put("storedTokens", List.of(Map.of("id", 9217)));
        order.put("custAttrs", List.of(
                Map.of("rid", "PrevStatus", "valAsStr", "Preparing"),
                Map.of("rid", "PmoResultCode", "valAsStr", "Approved")));
        return order;
    }

    private static Map<String, Object> contractPurchase() {
        Map<String, Object> tran = new LinkedHashMap<>();
        tran.put("approvalCode", APPROVAL_CODE);
        tran.put("actionId", "230314-06303941-0024iz=");
        tran.put("orderId", 11338);
        tran.put("terminalId", 1);
        tran.put("merchantId", 1);
        tran.put("billingStatus", "Normal");
        tran.put("isReversal", false);
        tran.put("ridByAcquirer", "230314000000002720");
        tran.put("ridByPmo", "230314000000002720");
        tran.put("regTime", "2023-03-14 10:30:39");
        tran.put("clearDay", "2020-06-18");
        tran.put("clearAmount", 5);
        tran.put("clearCcy", "AZN");
        tran.put("amount", 5);
        tran.put("rrn", RRN);
        tran.put("currency", "AZN");
        tran.put("description", "Purchase");
        tran.put("phase", "Single");
        tran.put("type", "Purchase");
        return tran;
    }

    private static Map<String, Object> contractSrcToken() {
        Map<String, Object> card = new LinkedHashMap<>();
        card.put("authentication", Map.of("needCvv2", false, "needTds", false));
        card.put("expiration", "0131");
        card.put("brand", "Visa");
        card.put("restoredFromId", 9217);
        card.put("issuerRid", "4268");
        Map<String, Object> token = new LinkedHashMap<>();
        token.put("id", 9216);
        token.put("paymentMethod", "Card");
        token.put("role", "Src");
        token.put("status", "Active");
        token.put("regTime", "2023-03-14 10:31:30");
        token.put("entryMode", "ECommerce");
        token.put("displayName", MASKED_CARD);
        token.put("owner", Map.of());
        token.put("card", card);
        return token;
    }

    // null в description или regTime убирает это поле из записи.
    private static Map<String, Object> record(String description, boolean isReversal, String regTime,
                                              Object rrn, Object approvalCode) {
        Map<String, Object> tran = contractPurchase();
        if (description == null) {
            tran.remove("description");
        } else {
            tran.put("description", description);
        }
        tran.put("isReversal", isReversal);
        if (regTime == null) {
            tran.remove("regTime");
        } else {
            tran.put("regTime", regTime);
        }
        tran.put("rrn", rrn);
        tran.put("approvalCode", approvalCode);
        return tran;
    }

    private static Map<String, Object> orderWithTrans(Object... trans) {
        Map<String, Object> order = fullOrder();
        order.put("trans", Arrays.asList(trans));
        return order;
    }

    private static Logger detailsLogger() {
        return (Logger) LoggerFactory.getLogger(ProviderOrderDetails.class);
    }
}
