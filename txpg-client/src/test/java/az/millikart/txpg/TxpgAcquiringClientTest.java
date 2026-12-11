package az.millikart.txpg;

import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import az.millikart.common.exception.BusinessException;
import az.millikart.common.exception.PaymentOutcomeUnknownException;
import az.millikart.txpg.dto.EcomCreateOrderResponse;
import az.millikart.txpg.dto.EcomCreateOrderRequest;
import az.millikart.txpg.dto.MoneyOperationResult;
import az.millikart.txpg.dto.NewOrder;
import az.millikart.txpg.dto.TerminalCheckResult;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.match.MockRestRequestMatchers;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestClient;

// «Шлюз отказал» и «исход неизвестен» нельзя путать: после неизвестного исхода повтор может провести деньги дважды.
class TxpgAcquiringClientTest {

    private static final String ORDER_ID = "1234567";

    private static final ProviderCredentials COMPANY_CREDENTIALS =
            new ProviderCredentials("TerminalSys/Admin", "company-password");

    private static final String TERMINAL_RID = "00044558";
    private static final BigDecimal AMOUNT = new BigDecimal("100.00");

    // Ответ на возврат дословно из контракта.
    private static final String CONFIRMED_BODY = "{\"tran\":{\"approvalCode\":\"340775\","
            + "\"match\":{\"tranActionId\":\"220613-09172925-000hbr=\",\"ridByPmo\":\"220613334596244733\"}}}";

    private TxpgAcquiringClient client;
    private MockRestServiceServer server;
    private ListAppender<ILoggingEvent> logEvents;
    private Level previousLevel;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        client = new TxpgAcquiringClient(
                builder.build(),
                "https://api.txpg.example.com",
                "https://gateway.txpg.example.com",
                "/order",
                "/order/{orderId}/exec-tran",
                "/order/{orderId}");

        logEvents = new ListAppender<>();
        logEvents.start();
        // Пароль ищем во всех строках лога, поэтому включаем DEBUG: тела запросов пишутся на нём.
        previousLevel = clientLogger().getLevel();
        clientLogger().setLevel(Level.TRACE);
        clientLogger().addAppender(logEvents);
    }

    @AfterEach
    void tearDown() {
        clientLogger().detachAppender(logEvents);
        clientLogger().setLevel(previousLevel);
    }

    // --- Отказ шлюза: деньги не двигались ---

    @Test
    void refund_errorCodeInsideSuccessfulResponse_isAPlainRefusal() {
        respondWith(withSuccess("{\"errorCode\":\"116\",\"errorDescription\":\"Not enough funds\"}",
                MediaType.APPLICATION_JSON));

        BusinessException thrown = Assertions.assertThrows(BusinessException.class, this::refund);
        Assertions.assertTrue(thrown.getMessage().contains("Not enough funds"),
                "the gateway's own wording must survive: " + thrown.getMessage());
    }

    @Test
    void refund_clientError_isAPlainRefusal() {
        respondWith(withBadRequest().body("{\"errorDescription\":\"Order already reversed\"}")
                .contentType(MediaType.APPLICATION_JSON));

        Assertions.assertThrows(BusinessException.class, this::refund);
    }

    @Test
    void completeDms_errorCodeInsideSuccessfulResponse_isAPlainRefusal() {
        respondWith(withSuccess("{\"errorCode\":\"116\",\"errorDescription\":\"Order not authorized\"}",
                MediaType.APPLICATION_JSON));

        Assertions.assertThrows(BusinessException.class, this::completeDms);
    }

    @Test
    void completeDms_clientError_isAPlainRefusal() {
        respondWith(withBadRequest().body("{\"errorDescription\":\"Unknown order\"}")
                .contentType(MediaType.APPLICATION_JSON));

        Assertions.assertThrows(BusinessException.class, this::completeDms);
    }

    // --- Исход неизвестен: операция могла пройти ---

    // Шлюз мог упасть уже после того, как провёл операцию.
    @Test
    void refund_serverError_leavesTheOutcomeUnknown() {
        respondWith(withServerError());

        Assertions.assertThrows(PaymentOutcomeUnknownException.class, this::refund);
    }

    // Таймаут не говорит, прошёл возврат или нет.
    @Test
    void refund_readTimeout_leavesTheOutcomeUnknown() {
        respondWith(request -> {
            throw new IOException("Read timed out");
        });

        Assertions.assertThrows(PaymentOutcomeUnknownException.class, this::refund);
    }

    @Test
    void completeDms_serverError_leavesTheOutcomeUnknown() {
        respondWith(withServerError());

        Assertions.assertThrows(PaymentOutcomeUnknownException.class, this::completeDms);
    }

    @Test
    void completeDms_connectionFailure_leavesTheOutcomeUnknown() {
        respondWith(request -> {
            throw new IOException("Connection refused");
        });

        Assertions.assertThrows(PaymentOutcomeUnknownException.class, this::completeDms);
    }

    // --- Что уходит шлюзу ---

    // Без суммы в запросе эквайер спишет весь холд.
    @Test
    void completeDms_sendsClearingPhaseWithTheAmount() {
        server.expect(requestTo(Matchers.containsString("/order/" + ORDER_ID + "/exec-tran")))
                .andExpect(MockRestRequestMatchers.content()
                        .json("{\"tran\":{\"phase\":\"Clearing\",\"amount\":\"500.00\"}}", true))
                .andRespond(withSuccess(CONFIRMED_BODY, MediaType.APPLICATION_JSON));

        // Целая сумма должна уйти с двумя знаками после точки.
        client.completeDms(ORDER_ID, COMPANY_CREDENTIALS,
                new BigDecimal("500"));

        server.verify();
    }

    // Сумма не должна уйти в виде "1E+3": BigDecimal.toString() может дать такую запись.
    @Test
    void refund_sendsThePlainAmountNotScientificNotation() {
        server.expect(requestTo(Matchers.containsString("/order/" + ORDER_ID + "/exec-tran")))
                .andExpect(MockRestRequestMatchers.content()
                        .json("{\"tran\":{\"phase\":\"Single\",\"type\":\"Refund\",\"amount\":\"1000.00\"}}", true))
                .andRespond(withSuccess(CONFIRMED_BODY, MediaType.APPLICATION_JSON));

        client.refund(ORDER_ID, COMPANY_CREDENTIALS,
                new BigDecimal("1E+3"));

        server.verify();
    }

    // Все вызовы идут с логином и паролем компании, логин не меняется.
    @Test
    void everyCall_authenticatesWithTheCompanyCredentials() {
        String basic = "Basic " + java.util.Base64.getEncoder().encodeToString(
                "TerminalSys/Admin:company-password".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        server.expect(requestTo(Matchers.containsString("/order/" + ORDER_ID + "/exec-tran")))
                .andExpect(MockRestRequestMatchers.header("Authorization", basic))
                .andRespond(withSuccess(CONFIRMED_BODY, MediaType.APPLICATION_JSON));
        server.expect(requestTo(Matchers.containsString("/order/" + ORDER_ID + "/exec-tran")))
                .andExpect(MockRestRequestMatchers.header("Authorization", basic))
                .andRespond(withSuccess(CONFIRMED_BODY, MediaType.APPLICATION_JSON));
        server.expect(requestTo(Matchers.containsString("/order/" + ORDER_ID)))
                .andExpect(MockRestRequestMatchers.header("Authorization", basic))
                .andRespond(withSuccess("{\"order\":{\"status\":\"FullyPaid\"}}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://gateway.txpg.example.com/order?terminalRid=" + TERMINAL_RID))
                .andExpect(MockRestRequestMatchers.header("Authorization", basic))
                .andRespond(withSuccess("{\"order\":{\"id\":987654,\"password\":\"p\",\"hppUrl\":\"https://x\"}}",
                        MediaType.APPLICATION_JSON));

        client.completeDms(ORDER_ID, COMPANY_CREDENTIALS, AMOUNT);
        client.refund(ORDER_ID, COMPANY_CREDENTIALS, AMOUNT);
        client.getOrderStatus(ORDER_ID, "order-password", COMPANY_CREDENTIALS);
        client.checkOrderCreation(COMPANY_CREDENTIALS, TERMINAL_RID);

        server.verify();
        Assertions.assertTrue(allLogs().noneMatch(m -> m.contains("company-password")),
                "the company password is never logged");
    }

    // --- Успех — только с подтверждением эквайера ---

    @Test
    void refund_confirmedResponse_yieldsAllThreeIdentifiers() {
        respondWith(withSuccess(CONFIRMED_BODY, MediaType.APPLICATION_JSON));

        MoneyOperationResult result = refund();

        Assertions.assertEquals("340775", result.approvalCode());
        Assertions.assertEquals("220613-09172925-000hbr=", result.tranActionId());
        Assertions.assertEquals("220613334596244733", result.ridByPmo());
        Assertions.assertNotNull(result.raw(), "the raw body must be kept for providerResponse");
        Assertions.assertTrue(result.raw().containsKey("tran"), "the raw body is the response as it came");
    }

    // Нет ошибки — ещё не успех. Без tran.match.ridByPmo исход неизвестен: 502, а не 400.
    @Test
    void refund_responseWithoutRidByPmo_leavesTheOutcomeUnknown() {
        respondWith(withSuccess("{\"tran\":{\"approvalCode\":\"340775\","
                + "\"match\":{\"tranActionId\":\"220613-09172925-000hbr=\"}}}", MediaType.APPLICATION_JSON));

        PaymentOutcomeUnknownException thrown =
                Assertions.assertThrows(PaymentOutcomeUnknownException.class, this::refund);
        Assertions.assertTrue(thrown.getMessage().contains("tran.match.ridByPmo"),
                "the message must name the missing field: " + thrown.getMessage());
        Assertions.assertTrue(errorLogs().anyMatch(m -> m.contains("NO CONFIRMATION") && m.contains("tranActionId")),
                "the full body must be in the ERROR log so a shape mismatch is visible at once");
    }

    @Test
    void completeDms_emptyObjectResponse_leavesTheOutcomeUnknown() {
        respondWith(withSuccess("{}", MediaType.APPLICATION_JSON));

        PaymentOutcomeUnknownException thrown =
                Assertions.assertThrows(PaymentOutcomeUnknownException.class, this::completeDms);
        Assertions.assertTrue(thrown.getMessage().contains("tran.match.ridByPmo"), thrown.getMessage());
    }

    // Неверный тип match — это «не подтверждено», а не ClassCastException.
    @Test
    void refund_matchIsNotAnObject_leavesTheOutcomeUnknownWithoutClassCast() {
        respondWith(withSuccess("{\"tran\":{\"approvalCode\":\"340775\",\"match\":\"220613334596244733\"}}",
                MediaType.APPLICATION_JSON));

        assertUnconfirmedNotWrapped(Assertions.assertThrows(PaymentOutcomeUnknownException.class, this::refund));
    }

    @Test
    void completeDms_matchIsANumber_leavesTheOutcomeUnknownWithoutClassCast() {
        respondWith(withSuccess("{\"tran\":{\"match\":42}}", MediaType.APPLICATION_JSON));

        assertUnconfirmedNotWrapped(Assertions.assertThrows(PaymentOutcomeUnknownException.class, this::completeDms));
    }

    // Одного типа исключения мало: в него заворачивается и ClassCastException. Поэтому проверяем текст и отсутствие
    // cause.
    private static void assertUnconfirmedNotWrapped(PaymentOutcomeUnknownException thrown) {
        Assertions.assertTrue(thrown.getMessage().contains("tran.match.ridByPmo"),
                "must be the confirmation verdict, not a wrapped failure: " + thrown.getMessage());
        Assertions.assertNull(thrown.getCause(),
                "a wrapped exception (e.g. ClassCastException) would show up as the cause: " + thrown.getCause());
    }

    @Test
    void refund_ridByPmoAsNumber_isAcceptedAsText() {
        respondWith(withSuccess("{\"tran\":{\"approvalCode\":\"340775\","
                + "\"match\":{\"tranActionId\":\"220613-09172925-000hbr=\",\"ridByPmo\":220613334596244733}}}",
                MediaType.APPLICATION_JSON));

        MoneyOperationResult result = refund();

        Assertions.assertEquals("220613334596244733", result.ridByPmo());
    }

    // Без approvalCode операция всё равно успешна, но в логе есть WARN.
    @Test
    void refund_ridByPmoWithoutApprovalCode_isConfirmedButWarned() {
        respondWith(withSuccess("{\"tran\":{\"match\":{\"tranActionId\":\"220613-09172925-000hbr=\","
                + "\"ridByPmo\":\"220613334596244733\"}}}", MediaType.APPLICATION_JSON));

        MoneyOperationResult result = refund();

        Assertions.assertEquals("220613334596244733", result.ridByPmo());
        Assertions.assertNull(result.approvalCode());
        Assertions.assertTrue(warnLogs().anyMatch(m -> m.contains("approvalCode")),
                "a missing approvalCode must be visible in the WARN log");
    }

    // Без tranActionId операция тоже успешна, с WARN в логе.
    @Test
    void completeDms_ridByPmoWithoutTranActionId_isConfirmedButWarned() {
        respondWith(withSuccess("{\"tran\":{\"approvalCode\":\"340775\",\"match\":{\"ridByPmo\":\"220613334596244733\"}}}",
                MediaType.APPLICATION_JSON));

        MoneyOperationResult result = completeDms();

        Assertions.assertEquals("220613334596244733", result.ridByPmo());
        Assertions.assertNull(result.tranActionId());
        Assertions.assertTrue(warnLogs().anyMatch(m -> m.contains("tranActionId")));
    }

    // Пустой ridByPmo ничего не подтверждает.
    @Test
    void refund_blankRidByPmo_leavesTheOutcomeUnknown() {
        respondWith(withSuccess("{\"tran\":{\"match\":{\"ridByPmo\":\"  \"}}}", MediaType.APPLICATION_JSON));

        Assertions.assertThrows(PaymentOutcomeUnknownException.class, this::refund);
    }

    // Объект вместо ridByPmo не должен сойти за подтверждение.
    @Test
    void refund_ridByPmoAsObject_leavesTheOutcomeUnknown() {
        respondWith(withSuccess("{\"tran\":{\"match\":{\"ridByPmo\":{}}}}", MediaType.APPLICATION_JSON));

        assertUnconfirmedNotWrapped(Assertions.assertThrows(PaymentOutcomeUnknownException.class, this::refund));
    }

    @Test
    void refund_ridByPmoAsList_leavesTheOutcomeUnknown() {
        respondWith(withSuccess("{\"tran\":{\"match\":{\"ridByPmo\":[]}}}", MediaType.APPLICATION_JSON));

        assertUnconfirmedNotWrapped(Assertions.assertThrows(PaymentOutcomeUnknownException.class, this::refund));
    }

    @Test
    void refund_ridByPmoAsNestedObject_leavesTheOutcomeUnknown() {
        respondWith(withSuccess("{\"tran\":{\"match\":{\"ridByPmo\":{\"id\":\"x\"}}}}", MediaType.APPLICATION_JSON));

        PaymentOutcomeUnknownException thrown =
                Assertions.assertThrows(PaymentOutcomeUnknownException.class, this::refund);
        assertUnconfirmedNotWrapped(thrown);
        Assertions.assertFalse(thrown.getMessage().contains("{id=x}"),
                "a java rendering of the structure must not leak into the verdict: " + thrown.getMessage());
    }

    // Объект вместо approvalCode — «нет значения», но операция остаётся подтверждённой.
    @Test
    void refund_approvalCodeAsObject_isTreatedAsAbsent() {
        respondWith(withSuccess("{\"tran\":{\"approvalCode\":{\"code\":\"340775\"},"
                + "\"match\":{\"tranActionId\":\"220613-09172925-000hbr=\",\"ridByPmo\":\"220613334596244733\"}}}",
                MediaType.APPLICATION_JSON));

        MoneyOperationResult result = refund();

        Assertions.assertEquals("220613334596244733", result.ridByPmo());
        Assertions.assertNull(result.approvalCode(), "a structure is not an approval code");
        Assertions.assertTrue(warnLogs().anyMatch(m -> m.contains("approvalCode")),
                "the missing approvalCode must be visible in the WARN log");
    }

    // Ответ с errorCode — это отказ (400), даже если подтверждения в нём нет.
    @Test
    void refund_errorCodeStillWinsOverMissingConfirmation() {
        respondWith(withSuccess("{\"errorCode\":\"116\",\"errorDescription\":\"Not enough funds\"}",
                MediaType.APPLICATION_JSON));

        BusinessException thrown = Assertions.assertThrows(BusinessException.class, this::refund);
        Assertions.assertTrue(thrown.getMessage().contains("Not enough funds"));
    }

    // --- Пароль заказа не попадает в лог ---

    private static final String ORDER_PASSWORD = "1h1pq153fk8xk";

    // Пароль приходит и в ответе на запрос статуса.
    private static final String ORDER_STATUS_BODY = "{\"order\":{\"id\":" + ORDER_ID + ","
            + "\"hppUrl\":\"https://test.millikart.az:8004\",\"password\":\"" + ORDER_PASSWORD + "\","
            + "\"status\":\"FullyPaid\",\"ridByMerchant\":\"123123871283618376123\",\"amount\":5,"
            + "\"currency\":\"AZN\"}}";

    // Новый пароль приходит в ответе на создание заказа.
    private static final String CREATED_ORDER_BODY = "{\"order\":{\"hppUrl\":\"https://test.millikart.az:8004\","
            + "\"id\":11338,\"status\":\"Preparing\",\"password\":\"" + ORDER_PASSWORD + "\"}}";

    // Пароль есть и в адресе запроса, и в ответе: ни оттуда, ни оттуда он не должен попасть в лог.
    @Test
    void getOrderStatus_neverLogsTheOrderPassword() {
        server.expect(requestTo(Matchers.containsString("/order/" + ORDER_ID + "?")))
                .andExpect(requestTo(Matchers.containsString("password=" + ORDER_PASSWORD)))
                .andExpect(MockRestRequestMatchers.method(HttpMethod.GET))
                .andRespond(withSuccess(ORDER_STATUS_BODY, MediaType.APPLICATION_JSON));

        Map<String, Object> order = client.getOrderStatus(ORDER_ID, ORDER_PASSWORD, COMPANY_CREDENTIALS);

        server.verify();
        Assertions.assertEquals("FullyPaid", order.get("status"), "the order object is what comes back");
        assertNoLogLineContains(ORDER_PASSWORD);
        Assertions.assertTrue(allLogs().anyMatch(m -> m.contains("/order/" + ORDER_ID) && !m.contains("?")),
                "the address must still be logged, without its query string: " + allLogs().toList());
        Assertions.assertTrue(allLogs().anyMatch(m -> m.contains("FullyPaid") && m.contains("ridByMerchant")),
                "the payload must still be logged, minus the password: " + allLogs().toList());
    }

    @Test
    void getOrderStatus_errorCode_neverLogsTheOrderPassword() {
        server.expect(requestTo(Matchers.containsString("password=" + ORDER_PASSWORD)))
                .andRespond(withSuccess("{\"errorCode\":\"116\",\"errorDescription\":\"Unknown order\"}",
                        MediaType.APPLICATION_JSON));

        Assertions.assertThrows(BusinessException.class,
                () -> client.getOrderStatus(ORDER_ID, ORDER_PASSWORD, COMPANY_CREDENTIALS));

        assertNoLogLineContains(ORDER_PASSWORD);
    }

    // Spring пишет адрес с паролем и в текст исключения.
    @Test
    void getOrderStatus_connectionFailure_neverLogsTheOrderPassword() {
        server.expect(requestTo(Matchers.containsString("password=" + ORDER_PASSWORD)))
                .andRespond(request -> {
                    throw new IOException("Read timed out");
                });

        Assertions.assertThrows(BusinessException.class,
                () -> client.getOrderStatus(ORDER_ID, ORDER_PASSWORD, COMPANY_CREDENTIALS));

        assertNoLogLineContains(ORDER_PASSWORD);
    }

    // Молчание и сбой эквайера на опросе статуса отличимы от его отказа: первое — «спросить позже», второе — нет.
    @Test
    void getOrderStatus_tellsNoAnswerFromARefusal() {
        server.expect(requestTo(Matchers.containsString("/order/" + ORDER_ID)))
                .andRespond(request -> {
                    throw new IOException("Read timed out");
                });
        Assertions.assertThrows(AcquirerUnreachableException.class,
                () -> client.getOrderStatus(ORDER_ID, ORDER_PASSWORD, COMPANY_CREDENTIALS));

        server.reset();
        server.expect(requestTo(Matchers.containsString("/order/" + ORDER_ID))).andRespond(withServerError());
        Assertions.assertThrows(AcquirerUnreachableException.class,
                () -> client.getOrderStatus(ORDER_ID, ORDER_PASSWORD, COMPANY_CREDENTIALS));

        server.reset();
        server.expect(requestTo(Matchers.containsString("/order/" + ORDER_ID)))
                .andRespond(withBadRequest().contentType(MediaType.APPLICATION_JSON)
                        .body("{\"errorDescription\":\"Unknown order\"}"));
        Assertions.assertThrows(AcquirerDeclinedException.class,
                () -> client.getOrderStatus(ORDER_ID, ORDER_PASSWORD, COMPANY_CREDENTIALS));

        server.reset();
        server.expect(requestTo(Matchers.containsString("/order/" + ORDER_ID)))
                .andRespond(withSuccess("{\"errorCode\":\"116\",\"errorDescription\":\"Unknown order\"}",
                        MediaType.APPLICATION_JSON));
        Assertions.assertThrows(AcquirerDeclinedException.class,
                () -> client.getOrderStatus(ORDER_ID, ORDER_PASSWORD, COMPANY_CREDENTIALS));
    }

    // Списанию и возврату пароль заказа не нужен: он не должен уходить в адресе.
    @Test
    void moneyCalls_sendNoOrderPassword() {
        String execTran = "https://api.txpg.example.com/order/" + ORDER_ID + "/exec-tran";
        server.expect(requestTo(execTran)).andRespond(withSuccess(CONFIRMED_BODY, MediaType.APPLICATION_JSON));
        server.expect(requestTo(execTran)).andRespond(withSuccess(CONFIRMED_BODY, MediaType.APPLICATION_JSON));

        client.completeDms(ORDER_ID, COMPANY_CREDENTIALS, AMOUNT);
        client.refund(ORDER_ID, COMPANY_CREDENTIALS, AMOUNT);

        server.verify();
        Assertions.assertTrue(allLogs().anyMatch(m -> m.contains("/order/" + ORDER_ID + "/exec-tran")),
                "the address must still be logged: " + allLogs().toList());
    }

    // Неподтверждённый ответ пишется в лог целиком, но без пароля, если он там окажется.
    @Test
    void refund_unconfirmedResponse_fullBodyLogIsWithoutSecrets() {
        server.expect(requestTo(Matchers.containsString("/order/" + ORDER_ID + "/exec-tran")))
                .andRespond(withSuccess("{\"tran\":{\"approvalCode\":\"340775\"},\"password\":\"" + ORDER_PASSWORD + "\"}",
                        MediaType.APPLICATION_JSON));

        Assertions.assertThrows(PaymentOutcomeUnknownException.class,
                () -> client.refund(ORDER_ID, COMPANY_CREDENTIALS, AMOUNT));

        assertNoLogLineContains(ORDER_PASSWORD);
        Assertions.assertTrue(errorLogs().anyMatch(m -> m.contains("NO CONFIRMATION") && m.contains("340775")),
                "the rest of the body must still be in the ERROR log");
    }

    // Ответ на создание заказа пишется в лог с маской, а сам пароль возвращается: он нужен для перехода на оплату.
    @Test
    void createEcomOrder_neverLogsTheOrderPassword() {
        server.expect(requestTo("https://gateway.txpg.example.com/order?terminalRid=" + TERMINAL_RID))
                .andExpect(MockRestRequestMatchers.method(HttpMethod.POST))
                .andRespond(withSuccess(CREATED_ORDER_BODY, MediaType.APPLICATION_JSON));
        NewOrder order = new NewOrder(false, new BigDecimal("5.00"), "AZN", "fixture", null);

        EcomCreateOrderResponse response = client.createEcomOrder(order, COMPANY_CREDENTIALS, TERMINAL_RID,
                UUID.randomUUID(), "https://pay.example.com/api/v1/payment-links/redirect/x");

        server.verify();
        Assertions.assertEquals(ORDER_PASSWORD, response.order().password(), "the password is returned, only not logged");
        Assertions.assertTrue(allLogs().anyMatch(m -> m.contains("PROVIDER RESP BODY [createEcomOrder]")),
                "the DEBUG body line must have been captured, or this test proves nothing: " + allLogs().toList());
        assertNoLogLineContains(ORDER_PASSWORD);
    }

    // Заказ создаётся на терминале провайдера, данные плательщика уходят в tdsPresetAreq, но не в лог.
    @Test
    void createEcomOrder_sendsTheTerminalAndThePayer() {
        server.expect(requestTo("https://gateway.txpg.example.com/order?terminalRid=00044558"))
                .andExpect(MockRestRequestMatchers.content().json("""
                        {"order": {"typeRid": "Order_SMS", "tdsPresetAreq": {"cardholderName": "Test Testov",
                         "email": "test@test.az", "mobilePhone": {"subscriber": "703301025", "cc": "994"}}}}""", false))
                .andExpect(MockRestRequestMatchers.jsonPath("$.order.billingAddress").doesNotExist())
                .andExpect(MockRestRequestMatchers.jsonPath("$.order.tdsPresetAreq.homePhone").doesNotExist())
                .andRespond(withSuccess(CREATED_ORDER_BODY, MediaType.APPLICATION_JSON));
        NewOrder order = new NewOrder(false, new BigDecimal("5.00"), "AZN", "fixture",
                new EcomCreateOrderRequest.TdsPresetAreq("Test Testov", "test@test.az",
                        new EcomCreateOrderRequest.Phone("703301025", "994")));

        client.createEcomOrder(order, COMPANY_CREDENTIALS, TERMINAL_RID, UUID.randomUUID(),
                "https://pay.example.com/api/v1/payment-links/redirect/x");

        server.verify();
        assertNoLogLineContains("test@test.az");
        assertNoLogLineContains("703301025");
    }

    @Test
    void createEcomOrder_withoutAPayer_sendsNoTdsPresetAreq() {
        server.expect(requestTo("https://gateway.txpg.example.com/order?terminalRid=" + TERMINAL_RID))
                .andExpect(MockRestRequestMatchers.jsonPath("$.order.typeRid").value("Order_DMS"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.order.tdsPresetAreq").doesNotExist())
                .andRespond(withSuccess(CREATED_ORDER_BODY, MediaType.APPLICATION_JSON));

        client.createEcomOrder(new NewOrder(true, new BigDecimal("5.00"), "AZN", "dms", null),
                COMPANY_CREDENTIALS, TERMINAL_RID, UUID.randomUUID(), "https://pay.example.com/r/1");

        server.verify();
    }

    // Без маски в toString() пароль попал бы в лог вместе с ответом.
    @Test
    void ecomCreateOrderResponse_toString_masksThePasswordAndKeepsTheRest() {
        EcomCreateOrderResponse.Order order = new EcomCreateOrderResponse.Order(
                "https://test.millikart.az:8004", 11338L, "Preparing", ORDER_PASSWORD);
        EcomCreateOrderResponse response = new EcomCreateOrderResponse(order);

        for (String rendered : List.of(order.toString(), response.toString())) {
            Assertions.assertFalse(rendered.contains(ORDER_PASSWORD), rendered);
            Assertions.assertTrue(rendered.contains("password=***"), rendered);
            Assertions.assertTrue(rendered.contains("https://test.millikart.az:8004"), rendered);
            Assertions.assertTrue(rendered.contains("11338"), rendered);
            Assertions.assertTrue(rendered.contains("Preparing"), rendered);
        }
        Assertions.assertEquals(ORDER_PASSWORD, order.password(), "masking is for toString() only");
    }

    // Маска не должна скрывать, что пароля нет.
    @Test
    void ecomCreateOrderResponse_toString_showsAMissingPasswordAsNull() {
        String rendered = new EcomCreateOrderResponse.Order("https://test.millikart.az:8004", 11338L, "Preparing", null).toString();

        Assertions.assertTrue(rendered.contains("password=null"), rendered);
    }

    private void assertNoLogLineContains(String secret) {
        List<String> offending = allLogs().filter(m -> m.contains(secret)).toList();
        Assertions.assertTrue(offending.isEmpty(), "the order password reached the log: " + offending);
        Assertions.assertFalse(allLogs().toList().isEmpty(), "nothing was logged at all, so nothing was checked");
    }

    private void respondWith(ResponseCreator responseCreator) {
        server.expect(requestTo(Matchers.containsString("/order/" + ORDER_ID + "/exec-tran")))
                .andRespond(responseCreator);
    }

    private MoneyOperationResult refund() {
        return client.refund(ORDER_ID, COMPANY_CREDENTIALS, AMOUNT);
    }

    private MoneyOperationResult completeDms() {
        return client.completeDms(ORDER_ID, COMPANY_CREDENTIALS, AMOUNT);
    }

    private static Logger clientLogger() {
        return (Logger) LoggerFactory.getLogger(TxpgAcquiringClient.class);
    }

    private Stream<String> warnLogs() {
        return logsAt(Level.WARN);
    }

    private Stream<String> errorLogs() {
        return logsAt(Level.ERROR);
    }

    private Stream<String> logsAt(Level level) {
        return logEvents.list.stream()
                .filter(event -> event.getLevel() == level)
                .map(ILoggingEvent::getFormattedMessage);
    }

    // Вместе с исключениями: в их тексте может быть адрес с паролем.
    private Stream<String> allLogs() {
        return logEvents.list.stream().map(event -> {
            StringBuilder line = new StringBuilder(event.getFormattedMessage());
            for (var proxy = event.getThrowableProxy(); proxy != null; proxy = proxy.getCause()) {
                line.append(" | ").append(proxy.getClassName()).append(": ").append(proxy.getMessage());
            }
            return line.toString();
        });
    }

    // --- Кнопка «Тест»: пробный заказ ---

    // Заказ создан — значит, логин с паролем верны и терминал принимает оплату.
    @Test
    void terminalCheck_orderCreated_isOk() {
        server.expect(requestTo("https://gateway.txpg.example.com/order?terminalRid=" + TERMINAL_RID))
                .andExpect(MockRestRequestMatchers.method(HttpMethod.POST))
                .andExpect(MockRestRequestMatchers.header("Authorization", Matchers.startsWith("Basic ")))
                .andRespond(withSuccess("{\"order\":{\"id\":987654,\"password\":\"p\",\"hppUrl\":\"https://x\"}}",
                        MediaType.APPLICATION_JSON));

        Assertions.assertEquals(TerminalCheckResult.Outcome.OK,
                client.checkOrderCreation(new ProviderCredentials("TerminalSys/Admin", "right"), TERMINAL_RID).outcome());
        server.verify();
    }

    // Настоящий ответ провайдера на неверный пароль.
    @Test
    void terminalCheck_invalidLogin_isInvalidCredentials() {
        server.expect(requestTo("https://gateway.txpg.example.com/order?terminalRid=" + TERMINAL_RID))
                .andRespond(withSuccess("{\"errorCode\":\"InvalidLogin\",\"errorDescription\":\"Invalid login or password\"}",
                        MediaType.APPLICATION_JSON));

        TerminalCheckResult result = client.checkOrderCreation(new ProviderCredentials("TerminalSys/Admin", "wrong"), TERMINAL_RID);

        Assertions.assertEquals(TerminalCheckResult.Outcome.INVALID_CREDENTIALS, result.outcome());
        Assertions.assertEquals("InvalidLogin", result.providerErrorCode());
        Assertions.assertEquals("Invalid login or password", result.providerMessage());
    }

    // Смотрим на код в теле, а не на HTTP-статус: этот же код приходит и с 4xx.
    @Test
    void terminalCheck_invalidLoginInA4xx_isStillInvalidCredentials() {
        server.expect(requestTo("https://gateway.txpg.example.com/order?terminalRid=" + TERMINAL_RID))
                .andRespond(withBadRequest().contentType(MediaType.APPLICATION_JSON)
                        .body("{\"errorCode\":\"InvalidLogin\",\"errorDescription\":\"Invalid login or password\"}"));

        Assertions.assertEquals(TerminalCheckResult.Outcome.INVALID_CREDENTIALS,
                client.checkOrderCreation(new ProviderCredentials("TerminalSys/Admin", "wrong"), TERMINAL_RID).outcome());
    }

    // Другой отказ нельзя выдавать за неверный пароль: администратор стал бы менять исправный.
    @Test
    void terminalCheck_otherProviderError_isRejectedWithItsWords() {
        server.expect(requestTo("https://gateway.txpg.example.com/order?terminalRid=" + TERMINAL_RID))
                .andRespond(withSuccess("{\"errorCode\":\"MerchantBlocked\",\"errorDescription\":\"Merchant is blocked\"}",
                        MediaType.APPLICATION_JSON));

        TerminalCheckResult result = client.checkOrderCreation(new ProviderCredentials("TerminalSys/Admin", "right"), TERMINAL_RID);

        Assertions.assertEquals(TerminalCheckResult.Outcome.REJECTED, result.outcome());
        Assertions.assertEquals("Merchant is blocked", result.providerMessage());
    }

    // Сбой провайдера не значит, что пароль неверный.
    @Test
    void terminalCheck_serverError_isUnreachableNotInvalid() {
        server.expect(requestTo("https://gateway.txpg.example.com/order?terminalRid=" + TERMINAL_RID))
                .andRespond(withServerError());

        Assertions.assertEquals(TerminalCheckResult.Outcome.UNREACHABLE,
                client.checkOrderCreation(new ProviderCredentials("TerminalSys/Admin", "right"), TERMINAL_RID).outcome());
    }

    // Ошибка без кода — не успех: администратор увидел бы исправным терминал, который не принимает оплату.
    @Test
    void terminalCheck_errorWithABodyButNoErrorCode_isOrderNotCreated() {
        server.expect(requestTo("https://gateway.txpg.example.com/order?terminalRid=" + TERMINAL_RID))
                .andRespond(withServerError().contentType(MediaType.APPLICATION_JSON).body("{\"message\":\"Internal error\"}"));
        server.expect(requestTo("https://gateway.txpg.example.com/order?terminalRid=" + TERMINAL_RID))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"status\":401,\"error\":\"Unauthorized\"}"));
        server.expect(requestTo("https://gateway.txpg.example.com/order?terminalRid=" + TERMINAL_RID))
                .andRespond(withStatus(HttpStatus.BAD_GATEWAY).contentType(MediaType.TEXT_HTML).body("<html>Bad gateway</html>"));

        TerminalCheckResult internal = client.checkOrderCreation(new ProviderCredentials("TerminalSys/Admin", "right"), TERMINAL_RID);
        TerminalCheckResult unauthorized = client.checkOrderCreation(new ProviderCredentials("TerminalSys/Admin", "right"), TERMINAL_RID);
        TerminalCheckResult badGateway = client.checkOrderCreation(new ProviderCredentials("TerminalSys/Admin", "right"), TERMINAL_RID);

        Assertions.assertEquals(TerminalCheckResult.Outcome.REJECTED, internal.outcome());
        Assertions.assertEquals("HTTP 500", internal.providerErrorCode());
        Assertions.assertEquals("Internal error", internal.providerMessage());
        Assertions.assertEquals(TerminalCheckResult.Outcome.REJECTED, unauthorized.outcome());
        Assertions.assertEquals("HTTP 401", unauthorized.providerErrorCode());
        Assertions.assertEquals(TerminalCheckResult.Outcome.REJECTED, badGateway.outcome());
        Assertions.assertEquals("Acquirer answered HTTP 502", badGateway.providerMessage());
    }

    // Ответ 200 без заказа — тоже не успех.
    @Test
    void terminalCheck_successWithoutAnOrder_isOrderNotCreated() {
        server.expect(requestTo("https://gateway.txpg.example.com/order?terminalRid=" + TERMINAL_RID))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://gateway.txpg.example.com/order?terminalRid=" + TERMINAL_RID))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        Assertions.assertEquals(TerminalCheckResult.Outcome.REJECTED,
                client.checkOrderCreation(new ProviderCredentials("TerminalSys/Admin", "right"), TERMINAL_RID).outcome());
        TerminalCheckResult emptyNotFound = client.checkOrderCreation(new ProviderCredentials("TerminalSys/Admin", "right"), TERMINAL_RID);
        Assertions.assertEquals(TerminalCheckResult.Outcome.REJECTED, emptyNotFound.outcome(),
                "a 4xx with an empty body is an answer, not an unreachable acquirer");
        Assertions.assertEquals("HTTP 404", emptyNotFound.providerErrorCode());
    }

    // Повторять проверку нельзя: каждый повтор создаёт у провайдера ещё один заказ.
    @Test
    void terminalCheck_isSentExactlyOnce() {
        server.expect(org.springframework.test.web.client.ExpectedCount.once(),
                        requestTo("https://gateway.txpg.example.com/order?terminalRid=" + TERMINAL_RID))
                .andRespond(withServerError());

        client.checkOrderCreation(new ProviderCredentials("TerminalSys/Admin", "right"), TERMINAL_RID);

        server.verify();
    }

    @Test
    void terminalCheck_neverLogsThePassword() {
        server.expect(requestTo("https://gateway.txpg.example.com/order?terminalRid=" + TERMINAL_RID))
                .andRespond(withSuccess("{\"errorCode\":\"InvalidLogin\",\"errorDescription\":\"Invalid login or password\"}",
                        MediaType.APPLICATION_JSON));

        client.checkOrderCreation(new ProviderCredentials("TerminalSys/Admin", "super-secret-terminal-password"), TERMINAL_RID);

        Assertions.assertTrue(logEvents.list.stream()
                        .noneMatch(event -> event.getFormattedMessage().contains("super-secret-terminal-password")),
                "the terminal password must never reach the logs");
    }

    // Путь с %s должен ронять старт: иначе каждый возврат уходит по неверному адресу.
    @Test
    void anExecTranPathInPrintfForm_failsTheStart() {
        IllegalStateException thrown = Assertions.assertThrows(IllegalStateException.class,
                () -> clientWithPaths("/order", "/order/%s/exec-tran", "/order/{orderId}"));
        Assertions.assertTrue(thrown.getMessage().contains("/order/%s/exec-tran"), thrown.getMessage());
    }

    @Test
    void aGetOrderPathWithoutTheOrderId_failsTheStart() {
        Assertions.assertThrows(IllegalStateException.class,
                () -> clientWithPaths("/order", "/order/{orderId}/exec-tran", "/order/%s"));
        Assertions.assertThrows(IllegalStateException.class,
                () -> clientWithPaths("/order", "/order/{orderId}/exec-tran", "/order"));
    }

    // Любая другая или вторая переменная в пути молча дала бы неверный адрес.
    @Test
    void anotherVariableOrTwoOfThem_failTheStart() {
        Assertions.assertThrows(IllegalStateException.class,
                () -> clientWithPaths("/order", "/order/{id}/exec-tran", "/order/{orderId}"));
        Assertions.assertThrows(IllegalStateException.class,
                () -> clientWithPaths("/order", "/order/{orderId}/exec-tran/{orderId}", "/order/{orderId}"));
        Assertions.assertThrows(IllegalStateException.class,
                () -> clientWithPaths("/order", "/order/{orderId}/{tran}", "/order/{orderId}"));
    }

    // В этот путь ничего не подставляется: переменная или % ушли бы провайдеру как есть.
    @Test
    void aCreateOrderPathWithPlaceholders_orBlank_failsTheStart() {
        Assertions.assertThrows(IllegalStateException.class,
                () -> clientWithPaths("/order/%s", "/order/{orderId}/exec-tran", "/order/{orderId}"));
        Assertions.assertThrows(IllegalStateException.class,
                () -> clientWithPaths("/order/{orderId}", "/order/{orderId}/exec-tran", "/order/{orderId}"));
        Assertions.assertThrows(IllegalStateException.class,
                () -> clientWithPaths(" ", "/order/{orderId}/exec-tran", "/order/{orderId}"));
    }

    // Иначе сервис не запустился бы с обычными настройками.
    @Test
    void theDefaultPaths_areAccepted() {
        Assertions.assertDoesNotThrow(() -> clientWithPaths("/order", "/order/{orderId}/exec-tran", "/order/{orderId}"));
    }

    private static TxpgAcquiringClient clientWithPaths(String createOrderPath, String execTranPath, String getOrderPath) {
        return new TxpgAcquiringClient(RestClient.builder().build(), "https://api.txpg.example.com",
                "https://gateway.txpg.example.com", createOrderPath, execTranPath, getOrderPath);
    }
}
