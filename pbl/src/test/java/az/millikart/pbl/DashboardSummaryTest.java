package az.millikart.pbl;

import az.millikart.common.testing.PostgresIntegrationTest;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import az.millikart.common.security.JwtProvider;
import az.millikart.common.security.UserPrincipal;
import az.millikart.pbl.domain.PaymentLink;
import az.millikart.pbl.domain.PaymentLinkStatus;
import az.millikart.pbl.domain.PaymentType;
import az.millikart.pbl.domain.Terminal;
import az.millikart.pbl.domain.Transaction;
import az.millikart.pbl.domain.TransactionRefund;
import az.millikart.pbl.domain.TransactionStatus;
import az.millikart.pbl.domain.UsageType;
import az.millikart.txpg.AcquiringClient;
import az.millikart.pbl.provider.StubAcquirerConfig;
import az.millikart.pbl.dto.DashboardSummaryResponse;
import az.millikart.pbl.repository.DashboardRepository;
import az.millikart.pbl.repository.PaymentLinkRepository;
import az.millikart.pbl.repository.TerminalRepository;
import az.millikart.pbl.repository.TransactionRefundRepository;
import az.millikart.pbl.repository.TransactionRepository;
import az.millikart.pbl.service.DashboardService;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

// Нужна настоящая PostgreSQL: в H2 функции дат работают иначе.
@PostgresIntegrationTest
@Import(StubAcquirerConfig.class)
public class DashboardSummaryTest {

    private static final int TERMINAL_A = 1001;
    private static final int TERMINAL_B = 2002;
    private static final String COMPANY_A = "company-a";
    private static final String COMPANY_B = "company-b";

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private TerminalRepository terminalRepository;
    @Autowired private PaymentLinkRepository paymentLinkRepository;
    @Autowired private TransactionRepository transactionRepository;
    @Autowired private TransactionRefundRepository transactionRefundRepository;
    @Autowired private AcquiringClient acquiringClient;
    @Autowired private DashboardRepository dashboardRepository;
    @Autowired private az.millikart.pbl.service.TerminalScope terminalScope;

    private ZoneId reportZone;
    private String adminToken;
    private String headAToken;
    private String headWithoutCompanyToken;
    private String unknownRoleToken;

    @BeforeEach
    public void setup() {
        Mockito.reset(acquiringClient);
        jdbcTemplate.update("DELETE FROM user_terminals");
        transactionRepository.deleteAll();
        paymentLinkRepository.deleteAll();
        terminalRepository.deleteAll();

        terminalRepository.save(terminal(TERMINAL_A, "Main e-commerce", COMPANY_A));
        terminalRepository.save(terminal(TERMINAL_B, "Other company terminal", COMPANY_B));

        // Должен совпадать с поясом отчёта в тестовом application.yaml.
        reportZone = ZoneId.of("Asia/Baku");

        adminToken = token("admin", "SYSTEM_ADMIN", null);
        headAToken = token("head-a", "COMPANY_HEAD", COMPANY_A);
        headWithoutCompanyToken = token("head-none", "COMPANY_HEAD", null);
        unknownRoleToken = token("weird", "MERCHANT_ADMIN", COMPANY_A);
    }

    // --- Доступ ---

    @Test
    public void companyHead_seesOnlyOwnCompanyMoney() throws Exception {
        paid(link(TERMINAL_A, "AZN"), "100.00");
        paid(link(TERMINAL_B, "AZN"), "999.00");

        JsonNode own = totals(summary(headAToken, ""), "AZN");
        Assertions.assertEquals(new BigDecimal("100.00"), amount(own, "netAmount"),
                "a company head must not see another company's money");
        Assertions.assertEquals(1, own.get("paidCount").asLong());
    }

    @Test
    public void systemAdmin_seesEveryCompany() throws Exception {
        paid(link(TERMINAL_A, "AZN"), "100.00");
        paid(link(TERMINAL_B, "AZN"), "999.00");

        Assertions.assertEquals(new BigDecimal("1099.00"),
                amount(totals(summary(adminToken, ""), "AZN"), "netAmount"),
                "SYSTEM_ADMIN is a global reader, as in listTransactions");
    }

    // Пользователю без компании — пустая сводка, а не 403, как и в списке операций.
    @Test
    public void companyHeadWithoutCompany_getsZeros_notForbidden() throws Exception {
        paid(link(TERMINAL_A, "AZN"), "100.00");

        JsonNode body = summary(headWithoutCompanyToken, "");
        Assertions.assertEquals(0, body.get("totals").size(), "no company means no money, not an error");
        Assertions.assertEquals(6, body.get("statusBreakdown").size(), "the shape stays the same");
        Assertions.assertEquals(24, body.get("hourlyTotals").size());
    }

    @Test
    public void unrecognisedRole_isRefused() throws Exception {
        mockMvc.perform(get("/api/v1/dashboard/summary")
                        .header(HttpHeaders.AUTHORIZATION, unknownRoleToken))
                .andExpect(status().isForbidden());
    }

    // --- Деньги ---

    @Test
    public void partialCapture_countsWhatWasCaptured_notWhatWasAuthorised() throws Exception {
        seed(link(TERMINAL_A, "AZN"), TransactionStatus.SUCCESS, "100.00", "60.00", "0.00", Instant.now());

        JsonNode azn = totals(summary(headAToken, ""), "AZN");
        Assertions.assertEquals(new BigDecimal("60.00"), amount(azn, "paidAmount"),
                "a partially captured payment brought 60, not the 100 it was authorised for");
        Assertions.assertEquals(new BigDecimal("60.00"), amount(azn, "netAmount"));
    }

    // Возвращённый платёж остаётся оплаченным: выручка уменьшается только на сумму возврата.
    @Test
    public void refundedPayment_staysPaid_andOnlyReducesNet() throws Exception {
        Transaction payment = seed(link(TERMINAL_A, "AZN"), TransactionStatus.PARTIALLY_REFUNDED,
                "100.00", "100.00", "30.00", Instant.now());
        refund(payment, "30.00", Instant.now());

        JsonNode azn = totals(summary(headAToken, ""), "AZN");
        Assertions.assertEquals(1, azn.get("paidCount").asLong(), "the money did arrive");
        Assertions.assertEquals(1, azn.get("refundedCount").asLong());
        Assertions.assertEquals(new BigDecimal("100.00"), amount(azn, "paidAmount"));
        Assertions.assertEquals(new BigDecimal("30.00"), amount(azn, "refundedAmount"));
        Assertions.assertEquals(new BigDecimal("70.00"), amount(azn, "netAmount"));
    }

    // Возврат вычитается в тот день, когда его сделали, а не в день платежа.
    @Test
    public void refundOfAnOlderPayment_countsOnTheDayItWasMade() throws Exception {
        Transaction older = seed(link(TERMINAL_A, "AZN"), TransactionStatus.PARTIALLY_REFUNDED,
                "100.00", null, "30.00", Instant.now().minus(10, ChronoUnit.DAYS));
        refund(older, "30.00", Instant.now());

        JsonNode body = summary(headAToken, "");
        JsonNode azn = totals(body, "AZN");
        Assertions.assertEquals(0, azn.get("paidCount").asLong(), "the payment itself is outside the window");
        Assertions.assertEquals(new BigDecimal("0.00"), amount(azn, "paidAmount"));
        Assertions.assertEquals(new BigDecimal("30.00"), amount(azn, "refundedAmount"));
        Assertions.assertEquals(new BigDecimal("-30.00"), amount(azn, "netAmount"));

        LocalDate today = LocalDate.now(reportZone);
        for (JsonNode day : body.get("dailyTotals")) {
            BigDecimal expected = LocalDate.parse(day.get("date").asText()).equals(today)
                    ? new BigDecimal("-30.00") : new BigDecimal("0.00");
            Assertions.assertEquals(0, expected.compareTo(new BigDecimal(day.get("netAmount").asText())),
                    "the refund lands on the day it was made, " + day);
        }

        JsonNode top = body.get("topTerminals");
        Assertions.assertEquals(1, top.size(), "a terminal with only a refund in the window is still listed");
        Assertions.assertEquals(new BigDecimal("-30.00"), amount(top.get(0), "netAmount"));
    }

    // Поздний возврат не меняет цифры прошлых дней.
    @Test
    public void refundAfterTheWindow_doesNotRewriteThePastWindow() throws Exception {
        Instant paidAt = Instant.now().minus(3, ChronoUnit.DAYS);
        Transaction payment = seed(link(TERMINAL_A, "AZN"), TransactionStatus.PARTIALLY_REFUNDED,
                "100.00", null, "40.00", paidAt);
        refund(payment, "40.00", Instant.now());

        Instant from = paidAt.minus(1, ChronoUnit.DAYS);
        Instant to = paidAt.plus(1, ChronoUnit.DAYS);
        JsonNode azn = totals(summary(headAToken, "?from=" + from + "&to=" + to), "AZN");
        Assertions.assertEquals(new BigDecimal("100.00"), amount(azn, "paidAmount"));
        Assertions.assertEquals(new BigDecimal("0.00"), amount(azn, "refundedAmount"),
                "the refund was made after this window closed");
        Assertions.assertEquals(new BigDecimal("100.00"), amount(azn, "netAmount"));
    }

    // Суммы в разных валютах складывать нельзя.
    @Test
    public void twoCurrencies_areNeverMerged() throws Exception {
        paid(link(TERMINAL_A, "AZN"), "100.00");
        paid(link(TERMINAL_A, "USD"), "50.00");

        JsonNode body = summary(headAToken, "");
        Assertions.assertEquals(2, body.get("totals").size(), "one row per currency, no grand total");
        Assertions.assertEquals(new BigDecimal("100.00"), amount(totals(body, "AZN"), "netAmount"));
        Assertions.assertEquals(new BigDecimal("50.00"), amount(totals(body, "USD"), "netAmount"));
    }

    // --- Период и часовой пояс ---

    @Test
    public void fromAfterTo_isRefused() throws Exception {
        mockMvc.perform(get("/api/v1/dashboard/summary")
                        .param("from", "2026-08-24T00:00:00Z")
                        .param("to", "2026-08-20T00:00:00Z")
                        .header(HttpHeaders.AUTHORIZATION, headAToken))
                .andExpect(status().isBadRequest());
    }

    // Слишком длинный период — отказ: молча урезанный дал бы цифры не за то время.
    @Test
    public void windowBeyondTheCap_isRefused() throws Exception {
        mockMvc.perform(get("/api/v1/dashboard/summary")
                        .param("from", "2026-01-01T00:00:00Z")
                        .param("to", "2026-08-24T00:00:00Z")
                        .header(HttpHeaders.AUTHORIZATION, headAToken))
                .andExpect(status().isBadRequest());
    }

    // День без оплат должен быть в ответе с нулём, иначе кажется, что данных нет.
    @Test
    public void dayWithoutPayments_isPresentWithZeros() throws Exception {
        paid(link(TERMINAL_A, "AZN"), "100.00");

        JsonNode daily = summary(headAToken, "").get("dailyTotals");
        Assertions.assertEquals(7, daily.size(), "seven whole days by default, gaps included");
        long empty = 0;
        for (JsonNode day : daily) {
            if (day.get("transactionCount").asLong() == 0) {
                empty++;
                Assertions.assertEquals(0, BigDecimal.ZERO.compareTo(new BigDecimal(day.get("netAmount").asText())),
                        "a day without payments is zero, not missing");
            }
        }
        Assertions.assertEquals(6, empty, "only today has a payment");
    }

    // Нужны два платежа по разные стороны полуночи: на одном ошибку в часовом поясе не видно.
    @Test
    public void paymentsStraddlingMidnight_landOnTheirOwnDays() throws Exception {
        // Обе даты в прошлом, чтобы тест не зависел от времени запуска.
        LocalDate before = LocalDate.now(reportZone).minusDays(2);
        LocalDate after = LocalDate.now(reportZone).minusDays(1);
        PaymentLink link = link(TERMINAL_A, "AZN");
        seed(link, TransactionStatus.SUCCESS, "100.00", null, "0.00",
                before.atTime(LocalTime.of(23, 30)).atZone(reportZone).toInstant());
        seed(link, TransactionStatus.SUCCESS, "100.00", null, "0.00",
                after.atTime(LocalTime.of(0, 30)).atZone(reportZone).toInstant());

        JsonNode daily = summary(headAToken, "").get("dailyTotals");
        // На пустом ответе цикл ниже ничего бы не проверил.
        Assertions.assertEquals(7, daily.size(), "seven days by default: " + daily);
        for (JsonNode day : daily) {
            LocalDate date = LocalDate.parse(day.get("date").asText());
            long expected = date.equals(before) || date.equals(after) ? 1 : 0;
            Assertions.assertEquals(expected, day.get("transactionCount").asLong(),
                    "23:30 and 00:30 in the report zone are two different days, " + date);
        }
    }

    // Берём Токио: на машине с бакинским временем не видно, что вместо пояса отчёта взят системный.
    @Test
    public void bucketsFollowTheConfiguredZone_notTheMachineZone() {
        ZoneId tokyo = ZoneId.of("Asia/Tokyo");
        DashboardService tokyoService = new DashboardService(dashboardRepository, terminalRepository, terminalScope, tokyo.getId());
        LocalDate before = LocalDate.now(tokyo).minusDays(2);
        LocalDate after = LocalDate.now(tokyo).minusDays(1);
        PaymentLink link = link(TERMINAL_A, "AZN");
        seed(link, TransactionStatus.SUCCESS, "100.00", null, "0.00",
                before.atTime(LocalTime.of(23, 30)).atZone(tokyo).toInstant());
        seed(link, TransactionStatus.SUCCESS, "100.00", null, "0.00",
                after.atTime(LocalTime.of(0, 30)).atZone(tokyo).toInstant());

        DashboardSummaryResponse summary = tokyoService.summary(null, null,
                new UserPrincipal("head-a", "head-a@test.com", "COMPANY_HEAD", COMPANY_A));

        Assertions.assertEquals("Asia/Tokyo", summary.window().zone(), "the answer names the zone it counted in");
        Assertions.assertEquals(7, summary.dailyTotals().size(), "seven days by default: " + summary.dailyTotals());
        for (DashboardSummaryResponse.DailyTotal day : summary.dailyTotals()) {
            long expected = day.date().equals(before) || day.date().equals(after) ? 1 : 0;
            Assertions.assertEquals(expected, day.transactionCount(),
                    "days are cut in the configured zone, not the machine's, " + day.date());
        }
    }

    @Test
    public void allSixStatuses_arePresentEvenWhenZero() throws Exception {
        paid(link(TERMINAL_A, "AZN"), "100.00");

        JsonNode breakdown = summary(headAToken, "").get("statusBreakdown");
        Assertions.assertEquals(TransactionStatus.values().length, breakdown.size());
        for (TransactionStatus status : TransactionStatus.values()) {
            Assertions.assertTrue(breakdown.findValuesAsText("status").contains(status.name()),
                    status + " must have a slice, even an empty one");
        }
    }

    @Test
    public void topTerminals_carryTheirRealLoginAndName() throws Exception {
        paid(link(TERMINAL_A, "AZN"), "100.00");

        JsonNode top = summary(headAToken, "").get("topTerminals");
        Assertions.assertEquals(1, top.size());
        Assertions.assertEquals(TERMINAL_A, top.get(0).get("terminalId").asInt());
        Assertions.assertEquals("Main e-commerce", top.get(0).get("terminalName").asText());
        Assertions.assertEquals("login-" + TERMINAL_A, top.get(0).get("terminalLogin").asText());
    }

    // --- Операция по номеру ---

    @Test
    public void transaction_isReadableById_byItsOwner() throws Exception {
        Transaction tx = paid(link(TERMINAL_A, "AZN"), "100.00");

        JsonNode body = exact(mockMvc.perform(
                        get("/api/v1/transactions/{id}", tx.getId())
                                .header(HttpHeaders.AUTHORIZATION, headAToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());

        Assertions.assertEquals(tx.getId().toString(), body.get("id").asText());
        Assertions.assertEquals("AZN", body.get("currency").asText());
        // Открытие карточки не должно обращаться к эквайеру.
        Mockito.verifyNoInteractions(acquiringClient);
    }

    @Test
    public void foreignTransaction_isNotReadableById() throws Exception {
        Transaction foreign = paid(link(TERMINAL_B, "AZN"), "100.00");

        mockMvc.perform(get("/api/v1/transactions/{id}", foreign.getId())
                        .header(HttpHeaders.AUTHORIZATION, headAToken))
                .andExpect(status().isForbidden());
    }

    // Главная берёт первую страницу как «последние операции», поэтому порядок важен.
    @Test
    public void transactionList_isOrderedNewestFirst() throws Exception {
        PaymentLink link = link(TERMINAL_A, "AZN");
        Instant now = Instant.now();
        seed(link, TransactionStatus.SUCCESS, "10.00", null, "0.00", now.minus(3, ChronoUnit.HOURS));
        Transaction newest = seed(link, TransactionStatus.SUCCESS, "20.00", null, "0.00", now);
        seed(link, TransactionStatus.SUCCESS, "30.00", null, "0.00", now.minus(1, ChronoUnit.HOURS));

        JsonNode content = exact(mockMvc.perform(get("/api/v1/transactions")
                        .param("page", "0").param("size", "10")
                        .header(HttpHeaders.AUTHORIZATION, headAToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).get("content");

        Assertions.assertEquals(3, content.size());
        Assertions.assertEquals(newest.getId().toString(), content.get(0).get("id").asText(),
                "the newest payment comes first, or 'recent transactions' means nothing");
    }

    // Сотрудник не должен видеть деньги соседнего терминала своей компании.
    @Test
    public void employee_countsOnlyAssignedTerminals() throws Exception {
        int sibling = TERMINAL_A + 1;
        terminalRepository.save(terminal(sibling, "Sibling terminal", COMPANY_A));
        String employeeId = "66666666-6666-6666-6666-666666666666";
        jdbcTemplate.update("INSERT INTO user_terminals (user_id, terminal_id, assigned_by, assigned_at) VALUES (?, ?, ?, now())",
                UUID.fromString(employeeId), TERMINAL_A, "head-a@test.com");
        paid(link(TERMINAL_A, "AZN"), "100.00");
        paid(link(sibling, "AZN"), "40.00");
        String employeeToken = "Bearer " + jwtProvider.generateToken(employeeId, "emp-a@test.com", "COMPANY_EMPLOYEE", COMPANY_A);

        JsonNode employee = summary(employeeToken, "");
        Assertions.assertEquals(1, totals(employee, "AZN").get("paidCount").asLong());
        Assertions.assertEquals(new BigDecimal("100.00"), amount(totals(employee, "AZN"), "paidAmount"));
        Assertions.assertEquals(1, employee.get("linkFunnel").get("created").asLong());

        JsonNode head = summary(headAToken, "");
        Assertions.assertEquals(2, totals(head, "AZN").get("paidCount").asLong());
        Assertions.assertEquals(2, head.get("linkFunnel").get("created").asLong());
    }

    // --- Воронка ссылок и время до оплаты ---

    // Ссылка считается на каждом шаге один раз, сколько бы ни было попыток. Период — по дате создания ссылки, а не
    // оплаты.
    @Test
    public void linkFunnel_countsEachLinkOncePerStep() throws Exception {
        link(TERMINAL_A, "AZN");
        attempt(link(TERMINAL_A, "AZN"), TransactionStatus.FAILED, false);
        PaymentLink declined = link(TERMINAL_A, "AZN");
        attempt(declined, TransactionStatus.FAILED, false);
        attempt(declined, TransactionStatus.FAILED, true);
        PaymentLink paidAfterAbandon = link(TERMINAL_A, "AZN");
        attempt(paidAfterAbandon, TransactionStatus.FAILED, false);
        attempt(paidAfterAbandon, TransactionStatus.SUCCESS, false);
        attempt(link(TERMINAL_A, "AZN"), TransactionStatus.AUTHORIZED, true);
        paid(backdatedLink(TERMINAL_A, UsageType.SINGLE, 10 * 24 * 3600L), "100.00");
        paid(link(TERMINAL_B, "AZN"), "100.00");

        JsonNode funnel = summary(headAToken, "").get("linkFunnel");
        Assertions.assertEquals(5, funnel.get("created").asLong());
        Assertions.assertEquals(4, funnel.get("opened").asLong());
        Assertions.assertEquals(3, funnel.get("paymentStarted").asLong());
        Assertions.assertEquals(2, funnel.get("paid").asLong());
    }

    // Многоразовые ссылки не считаем: у них время до оплаты — это срок жизни ссылки.
    @Test
    public void timeToPay_singleUseLinksOnly_medianAndRanges() throws Exception {
        paid(backdatedLink(TERMINAL_A, UsageType.SINGLE, 30 * 60L), "100.00");
        paid(backdatedLink(TERMINAL_A, UsageType.SINGLE, 3 * 3600L), "100.00");
        paid(backdatedLink(TERMINAL_A, UsageType.SINGLE, 2 * 24 * 3600L), "100.00");
        paid(backdatedLink(TERMINAL_A, UsageType.MULTIPLE, 5 * 3600L), "100.00");
        attempt(backdatedLink(TERMINAL_A, UsageType.SINGLE, 3600L), TransactionStatus.FAILED, true);

        JsonNode timeToPay = summary(headAToken, "").get("timeToPay");
        Assertions.assertEquals(3, timeToPay.get("paidLinks").asLong());
        long median = timeToPay.get("medianSeconds").asLong();
        // Минута запаса: попытка создаётся чуть позже сдвига времени ссылки.
        Assertions.assertTrue(median >= 3 * 3600L && median < 3 * 3600L + 60, "median was " + median);

        JsonNode buckets = timeToPay.get("buckets");
        Assertions.assertEquals(4, buckets.size());
        Assertions.assertEquals("UP_TO_1_HOUR", buckets.get(0).get("range").asText());
        Assertions.assertEquals(1, buckets.get(0).get("count").asLong());
        Assertions.assertEquals("UP_TO_1_DAY", buckets.get(1).get("range").asText());
        Assertions.assertEquals(1, buckets.get(1).get("count").asLong());
        Assertions.assertEquals("UP_TO_7_DAYS", buckets.get(2).get("range").asText());
        Assertions.assertEquals(1, buckets.get(2).get("count").asLong());
        Assertions.assertEquals("OVER_7_DAYS", buckets.get(3).get("range").asText());
        Assertions.assertEquals(0, buckets.get(3).get("count").asLong());
    }

    // Без оплат медиана — null, а не ноль: ноль читался бы как «платят мгновенно».
    @Test
    public void linkFunnelAndTimeToPay_withoutLinks_areZeros() throws Exception {
        JsonNode body = summary(headAToken, "");

        JsonNode funnel = body.get("linkFunnel");
        Assertions.assertEquals(0, funnel.get("created").asLong());
        Assertions.assertEquals(0, funnel.get("opened").asLong());
        Assertions.assertEquals(0, funnel.get("paymentStarted").asLong());
        Assertions.assertEquals(0, funnel.get("paid").asLong());
        JsonNode timeToPay = body.get("timeToPay");
        Assertions.assertEquals(0, timeToPay.get("paidLinks").asLong());
        Assertions.assertTrue(timeToPay.get("medianSeconds").isNull());
        Assertions.assertEquals(4, timeToPay.get("buckets").size());
    }

    private String token(String userId, String role, String companyId) {
        return "Bearer " + jwtProvider.generateToken(userId, userId + "@test.com", role, companyId);
    }

    private Terminal terminal(int id, String name, String companyId) {
        return Terminal.builder().id(id).name(name).login("login-" + id).terminalRid("TID-" + id)
                .companyId(companyId).build();
    }

    private PaymentLink link(int terminalId, String currency) {
        return paymentLinkRepository.saveAndFlush(PaymentLink.builder()
                .merchantOrderId("ORDER-" + UUID.randomUUID())
                .providerReference("REF-" + UUID.randomUUID())
                .terminalId(terminalId)
                .amount(new BigDecimal("100.00"))
                .currency(currency)
                .description("Link")
                .paymentType(PaymentType.SMS)
                .usageType(UsageType.SINGLE)
                .maxPayments(1)
                .currentPaymentsCount(0)
                .status(PaymentLinkStatus.ACTIVE)
                .expiresAt(Instant.now().plus(30, ChronoUnit.DAYS))
                .build());
    }

    private Transaction paid(PaymentLink link, String amount) {
        return seed(link, TransactionStatus.SUCCESS, amount, null, "0.00", Instant.now());
    }

    private Transaction attempt(PaymentLink link, TransactionStatus status, boolean cardSubmitted) {
        Transaction saved = seed(link, status, "100.00", null, "0.00", Instant.now());
        if (cardSubmitted) {
            jdbcTemplate.update("UPDATE transactions SET card_submitted = TRUE WHERE id = ?", saved.getId());
        }
        return saved;
    }

    // created_at заполняет Hibernate, поэтому сдвигаем его отдельным запросом.
    private PaymentLink backdatedLink(int terminalId, UsageType usageType, long ageSeconds) {
        PaymentLink saved = paymentLinkRepository.saveAndFlush(PaymentLink.builder()
                .merchantOrderId("ORDER-" + UUID.randomUUID())
                .providerReference("REF-" + UUID.randomUUID())
                .terminalId(terminalId)
                .amount(new BigDecimal("100.00"))
                .currency("AZN")
                .description("Link")
                .paymentType(PaymentType.SMS)
                .usageType(usageType)
                .maxPayments(usageType == UsageType.SINGLE ? 1 : 10)
                .currentPaymentsCount(0)
                .status(PaymentLinkStatus.ACTIVE)
                .expiresAt(Instant.now().plus(30, ChronoUnit.DAYS))
                .build());
        jdbcTemplate.update(
                "UPDATE payment_links SET created_at = created_at - CAST(? AS double precision) "
                        + "* INTERVAL '1 second' WHERE id = ?",
                (double) ageSeconds, saved.getId());
        return saved;
    }

    // created_at заполняет Hibernate, поэтому сдвигаем его отдельным запросом.
    private Transaction seed(PaymentLink link, TransactionStatus status,
                             String amount, String captured, String refunded, Instant at) {
        Transaction saved = transactionRepository.saveAndFlush(Transaction.builder()
                .link(link)
                .ridByMerchant(UUID.randomUUID())
                .providerOrderId("ORD-" + UUID.randomUUID())
                .providerPassword("secret")
                .amount(new BigDecimal(amount))
                .capturedAmount(captured == null ? null : new BigDecimal(captured))
                .refundedAmount(new BigDecimal(refunded))
                .status(status)
                .build());

        long delta = at.getEpochSecond() - saved.getCreatedAt().getEpochSecond();
        if (delta != 0) {
            // TIMESTAMPADD в PostgreSQL нет. Сдвигаем сохранённое время, чтобы не зависеть от часового пояса драйвера.
            jdbcTemplate.update(
                    "UPDATE transactions SET created_at = created_at + CAST(? AS double precision) "
                            + "* INTERVAL '1 second' WHERE id = ?",
                    (double) delta, saved.getId());
        }
        return saved;
    }

    private void refund(Transaction transaction, String amount, Instant at) {
        transactionRefundRepository.saveAndFlush(TransactionRefund.builder()
                .transaction(transaction)
                .amount(new BigDecimal(amount))
                .refundedAt(at)
                .ridByPmo("RID-" + UUID.randomUUID())
                .build());
    }

    private JsonNode summary(String token, String query) throws Exception {
        return exact(mockMvc.perform(get("/api/v1/dashboard/summary" + query)
                        .header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    // Нужны обе настройки: иначе Jackson превратит «100.00» в 100.0 или 1E+2.
    private static final ObjectMapper EXACT = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .nodeFactory(JsonNodeFactory.withExactBigDecimals(true))
            .build();

    private JsonNode exact(String json) throws Exception {
        return EXACT.readTree(json);
    }

    private static JsonNode totals(JsonNode body, String currency) {
        for (JsonNode row : body.get("totals")) {
            if (currency.equals(row.get("currency").asText())) {
                return row;
            }
        }
        throw new AssertionError("no totals for " + currency + " in " + body.get("totals"));
    }

    private static BigDecimal amount(JsonNode row, String field) {
        return new BigDecimal(row.get(field).asText());
    }
}
