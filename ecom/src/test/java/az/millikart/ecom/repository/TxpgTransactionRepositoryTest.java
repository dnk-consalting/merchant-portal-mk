package az.millikart.ecom.repository;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import az.millikart.ecom.config.TxpgProperties;
import az.millikart.ecom.dto.EcomTransactionFilter;
import az.millikart.ecom.service.EcomPaymentType;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

// Что уходит в Oracle провайдера. Сам SQL здесь не исполняется — их схему с пакетом RDX_Action
// не поднять ни в каком контейнере. Проверяется то, чья цена — чужие платежи на экране или
// упавшая выписка: скоуп и Р-71 в каждом запросе, пояс дат, колонки только из запроса провайдера.
@SuppressWarnings("unchecked")
class TxpgTransactionRepositoryTest {

    private static final List<String> MERCHANTS = List.of("123456789054321", "223456789054323");
    private static final Instant NOW = Instant.parse("2026-09-14T10:00:00Z");

    private NamedParameterJdbcTemplate jdbc;
    private TxpgTransactionRepository repository;

    @BeforeEach
    void setUp() {
        jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.query(anyString(), any(SqlParameterSource.class), any(RowMapper.class))).thenReturn(List.of());
        repository = new TxpgTransactionRepository(jdbc, new TxpgProperties(), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    // Скоуп — мерчанты логинов компаний (Р-97), и операция того же мерчанта, что и заказ: условие по
    // m.rid, а m стоит в join и на заказе, и на операции. Логинов терминалов в запросах больше нет.
    @Test
    void everyQueryCarriesTheMerchantScopeAndTheFinishedOrdersRule() {
        EcomTransactionFilter filter = filter(Instant.parse("2026-09-01T00:00:00Z"), NOW);

        repository.findOrderIds(filter, null, 26);
        repository.findRows(List.of(175533L), MERCHANTS, filter.dateFrom());
        repository.streamPeriodRows(filter, row -> { });

        List<Captured> queries = capturedQueries();
        Assertions.assertEquals(3, queries.size());
        for (Captured query : queries) {
            String sql = query.sql().replaceAll("\\s+", " ");
            Assertions.assertTrue(sql.contains("and m.rid in (:merchant_rids)"), sql);
            Assertions.assertTrue(sql.contains("join TXPG.merchant m on m.id = o.merchantid and m.id = tr.merchantid"), sql);
            Assertions.assertFalse(sql.contains("login"), sql);
            // Пустой статус — незнакомый (Р-71): без is null NULL not in (…) прятал заказ из страницы, итогов и
            // карточки (ECOM-NULL-STATUS).
            Assertions.assertTrue(sql.contains("and (o.status is null or o.status not in (:unfinished_statuses))"), sql);
            Assertions.assertEquals(MERCHANTS, query.params().getValue("merchant_rids"));
            Assertions.assertEquals(List.of("Preparing", "Expired"), query.params().getValue("unfinished_statuses"));
        }
    }

    // Фильтр по терминалу сервис уже сложил со скоупом: в запрос уходит то, что пришло, и только оно. Условие
    // стоит при каждом join мерчанта — в итогах их два, внешний запрос и выбор заказов периода.
    @Test
    void theNarrowedMerchantsAreTheOnlyScopeOfTheQuery() {
        Instant from = Instant.parse("2026-09-01T00:00:00Z");
        EcomTransactionFilter narrowed = new EcomTransactionFilter(List.of("M-1"), from, NOW, null, null, null, null);

        repository.findOrderIds(narrowed, null, 26);
        repository.streamPeriodRows(narrowed, row -> { });

        List<Captured> queries = capturedQueries();
        Assertions.assertEquals(2, queries.size());
        for (Captured query : queries) {
            String sql = query.sql().replaceAll("\\s+", " ");
            int merchantJoins = occurrences(sql, "join TXPG.merchant m on");
            Assertions.assertTrue(merchantJoins > 0, sql);
            Assertions.assertEquals(merchantJoins, occurrences(sql, "and m.rid in (:merchant_rids)"), sql);
            Assertions.assertEquals(merchantJoins, occurrences(sql, ":merchant_rids"), sql);
            Assertions.assertEquals(List.of("M-1"), query.params().getValue("merchant_rids"));
        }
    }

    // Р-87: тип оплаты — по операциям заказа, из тех же пар, что вид операции в Java. Условие стоит в
    // выборе заказов, поэтому одно и то же и на странице, и в итогах периода.
    @Test
    void thePaymentTypeFilterLooksAtTheOperationsOfTheOrder_onThePageAndInTheTotals() {
        Instant from = Instant.parse("2026-09-01T00:00:00Z");
        EcomTransactionFilter dms = new EcomTransactionFilter(MERCHANTS, from, NOW, null, null, null,
                EcomPaymentType.DMS);

        repository.findOrderIds(dms, null, 26);
        repository.streamPeriodRows(dms, row -> { });

        List<Captured> queries = capturedQueries();
        Assertions.assertEquals(2, queries.size());
        for (Captured query : queries) {
            String sql = query.sql().replaceAll("\\s+", " ");
            Assertions.assertTrue(sql.contains("and exists (select 1 from TXPG.tran pt where pt.orderid = o.id and ("
                    + "(pt.trantype = 'Purchase' and pt.phase = 'Auth') or (pt.trantype = 'Authorization' and pt.phase = 'Auth') "
                    + "or (pt.trantype = 'Purchase' and pt.phase = 'Clearing') or (pt.trantype = 'Capture' and pt.phase = 'Charge')))"),
                    sql);
        }
    }

    @Test
    void smsIsAPurchaseInOneMessage_andWithoutTheFilterThereIsNoTypeCondition() {
        Instant from = Instant.parse("2026-09-01T00:00:00Z");
        repository.findOrderIds(new EcomTransactionFilter(MERCHANTS, from, NOW, null, null, null,
                EcomPaymentType.SMS), null, 26);
        repository.findOrderIds(filter(from, NOW), null, 26);

        List<Captured> queries = capturedQueries();
        Assertions.assertTrue(queries.get(0).sql().replaceAll("\\s+", " ").contains(
                "and exists (select 1 from TXPG.tran pt where pt.orderid = o.id and ((pt.trantype = 'Purchase' and pt.phase = 'Single')))"),
                queries.get(0).sql());
        Assertions.assertFalse(queries.get(1).sql().contains("TXPG.tran pt"), queries.get(1).sql());
    }

    // Одна отсутствующая в схеме колонка роняет всю выписку (ORA-00904). Каждая ссылка alias.колонка во всех
    // ветках запросов сверяется с белым списком TxpgColumns; пароль заказа не выбирается никогда.
    @Test
    void onlyColumnsFromTheProviderQueryAreRead() {
        EcomTransactionFilter filter = filter(Instant.parse("2026-09-01T00:00:00Z"), NOW);
        EcomTransactionFilter everyBranch = new EcomTransactionFilter(List.of("M-1"),
                Instant.parse("2026-07-01T00:00:00Z"), Instant.parse("2026-08-01T00:00:00Z"),
                BigDecimal.ONE, BigDecimal.TEN, "175533", EcomPaymentType.DMS);

        repository.findOrderIds(everyBranch, 175600L, 26);
        repository.findRows(List.of(175533L), MERCHANTS, filter.dateFrom());
        repository.streamPeriodRows(everyBranch, row -> { });
        repository.streamPeriodRows(filter, row -> { });

        List<Captured> queries = capturedQueries();
        Assertions.assertEquals(4, queries.size());
        for (Captured query : queries) {
            TxpgColumns.assertOnlyProviderColumns(query.sql());
            Assertions.assertFalse(query.sql().toLowerCase().contains("password"), query.sql());
        }
    }

    // Сам белый список: опечатка в колонке, чужая колонка и чужая функция — отказ, а не молчание.
    @Test
    void theColumnWhitelistCatchesATypo() {
        TxpgColumns.assertOnlyProviderColumns("select tr.ridbyacq from TXPG.tran tr");
        for (String broken : List.of("select tr.ridbyaqc from TXPG.tran tr",
                "select tr.terminalid from TXPG.tran tr",
                "select o.password from TXPG.order_ o",
                "select TXPG.RDX_Action.getHighIdForTime(sysdate) from dual")) {
            Assertions.assertThrows(AssertionError.class, () -> TxpgColumns.assertOnlyProviderColumns(broken), broken);
        }
    }

    // Р-97: операция того же мерчанта, что и заказ, — в каждом join мерчанта, а не хотя бы в одном. В итогах
    // их два: без условия во внешнем запросе операция чужого мерчанта попала бы в итоги своего заказа.
    @Test
    void everyMerchantJoinTiesTheOperationToTheOrdersMerchant() {
        EcomTransactionFilter filter = filter(Instant.parse("2026-09-01T00:00:00Z"), NOW);

        repository.findOrderIds(filter, null, 26);
        repository.findRows(List.of(175533L), MERCHANTS, null);
        repository.streamPeriodRows(filter, row -> { });

        for (Captured query : capturedQueries()) {
            String sql = query.sql().replaceAll("\\s+", " ");
            Assertions.assertEquals(occurrences(sql, "join TXPG.merchant m on"),
                    occurrences(sql, "join TXPG.merchant m on m.id = o.merchantid and m.id = tr.merchantid"), sql);
        }
    }

    // Итоги считаются по потоку: аккумулятор закрывает заказ, когда номер сменился. Без order by o.id строки
    // одного заказа пришли бы вразбивку, и заказ посчитался бы несколько раз.
    @Test
    void thePeriodStreamKeepsTheRowsOfAnOrderTogether() {
        repository.streamPeriodRows(filter(Instant.parse("2026-09-01T00:00:00Z"), NOW), row -> { });

        String sql = capturedQueries().get(0).sql().replaceAll("\\s+", " ").trim();
        Assertions.assertTrue(sql.endsWith("order by o.id desc, tr.origtime, tr.ridbyacq"), sql);
    }

    // Р-147: холд без списания виден в странице, итогах и карточке — иначе его нечем списать из карточки
    // заказа (Р-125). Ловит возврат Authorized в незавершённые или условие «только со списанием».
    @Test
    void anAuthorizedOrderIsShownBeforeAnythingIsCaptured() {
        EcomTransactionFilter filter = filter(Instant.parse("2026-09-01T00:00:00Z"), NOW);
        repository.findOrderIds(filter, null, 26);
        repository.findRows(List.of(175533L), MERCHANTS, null);
        repository.streamPeriodRows(filter, row -> { });

        List<Captured> queries = capturedQueries();
        Assertions.assertEquals(3, queries.size());
        for (Captured query : queries) {
            String sql = query.sql().replaceAll("\\s+", " ");
            Assertions.assertFalse(sql.contains("Authorized"), sql);
            Assertions.assertFalse(((List<String>) query.params().getValue("unfinished_statuses")).contains("Authorized"));
        }
    }

    // Даты шлюза — местное время Баку без пояса: полночь по Баку — это 20:00 UTC накануне.
    @Test
    void periodBoundsAreSentAsLocalTimeOfTheGatewayZone() {
        repository.findOrderIds(filter(Instant.parse("2026-08-31T20:00:00Z"), Instant.parse("2026-09-01T20:00:00Z")),
                null, 26);

        MapSqlParameterSource params = capturedQueries().get(0).params();
        Assertions.assertEquals(LocalDateTime.parse("2026-09-01T00:00"), params.getValue("date_from"));
        Assertions.assertEquals(LocalDateTime.parse("2026-09-02T00:00"), params.getValue("date_to"));
    }

    @Test
    void gatewayTimesAreReadAsLocalTimeOfTheGatewayZone() throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString("order_id")).thenReturn("175700");
        when(rs.getTimestamp("tran_time")).thenReturn(Timestamp.valueOf(LocalDateTime.parse("2026-09-04T11:14:49")));
        doAnswer(invocation -> {
            invocation.getArgument(2, RowCallbackHandler.class).processRow(rs);
            return null;
        }).when(jdbc).query(anyString(), any(SqlParameterSource.class), any(RowCallbackHandler.class));
        List<TxpgStatementRow> rows = new ArrayList<>();

        repository.streamPeriodRows(filter(Instant.parse("2026-09-01T00:00:00Z"), NOW), rows::add);

        Assertions.assertEquals(Instant.parse("2026-09-04T07:14:49Z"), rows.get(0).tranAt());
        Assertions.assertNull(rows.get(0).orderCreatedAt());
    }

    // Р-149: маска провайдера несёт BIN, из ecom уходят только последние 4 цифры — на экран, в API и в Excel.
    // Ловит возврат rs.getString("card_mask") без обрезки.
    @Test
    void theCardMaskIsCutToTheLastFourDigitsWhenARowIsRead() throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString("order_id")).thenReturn("175700");
        when(rs.getString("card_mask")).thenReturn("401200******7742");
        doAnswer(invocation -> {
            invocation.getArgument(2, RowCallbackHandler.class).processRow(rs);
            return null;
        }).when(jdbc).query(anyString(), any(SqlParameterSource.class), any(RowCallbackHandler.class));
        List<TxpgStatementRow> rows = new ArrayList<>();

        repository.streamPeriodRows(filter(Instant.parse("2026-09-01T00:00:00Z"), NOW), rows::add);

        Assertions.assertEquals("*7742", rows.get(0).cardMask());
    }

    // Маска не той формы — «нет», а не кусок маски: на экран не попадает ничего, кроме четырёх цифр.
    @Test
    void anOddCardMaskGivesNothing() {
        Assertions.assertEquals("*3689", TxpgTransactionRepository.lastFourOnly("426863******3689"));
        Assertions.assertNull(TxpgTransactionRepository.lastFourOnly(null));
        Assertions.assertNull(TxpgTransactionRepository.lastFourOnly("123"));
        Assertions.assertNull(TxpgTransactionRepository.lastFourOnly("426863******36XX"));
        Assertions.assertNull(TxpgTransactionRepository.lastFourOnly("4268 63** **** 3689 "));
    }

    // У прошедшего периода скан по tran.id ограничен сверху; у текущего — нет: там граница упёрлась
    // бы в часы базы и отрезала платежи последних минут.
    @Test
    void aPastPeriodIsBoundedFromAbove_theCurrentOneIsNot() {
        repository.findOrderIds(filter(Instant.parse("2026-07-01T00:00:00Z"), Instant.parse("2026-08-01T00:00:00Z")),
                null, 26);
        repository.findOrderIds(filter(Instant.parse("2026-09-01T00:00:00Z"), NOW), null, 26);

        List<Captured> queries = capturedQueries();
        Assertions.assertTrue(queries.get(0).sql().contains(":scan_to"));
        Assertions.assertEquals(LocalDateTime.parse("2026-08-02T04:00"), queries.get(0).params().getValue("scan_to"));
        Assertions.assertFalse(queries.get(1).sql().contains(":scan_to"));
    }

    // На будущем времени getLowIdForTime не работает (провайдер, 14.09.2026). Ни в одном запросе
    // функция не получает время мимо часов самой базы — даже когда весь период в будущем.
    @Test
    void theIdWindowFunctionNeverGetsTimeBeyondTheDatabaseClock() {
        EcomTransactionFilter future = filter(NOW.plus(1, ChronoUnit.DAYS), NOW.plus(2, ChronoUnit.DAYS));

        repository.findOrderIds(future, null, 26);
        repository.findRows(List.of(175533L), MERCHANTS, future.dateFrom());
        repository.streamPeriodRows(future, row -> { });
        repository.findOrderIds(filter(Instant.parse("2026-07-01T00:00:00Z"), Instant.parse("2026-08-01T00:00:00Z")),
                null, 26);

        List<Captured> queries = capturedQueries();
        Assertions.assertEquals(4, queries.size());
        for (Captured query : queries) {
            int calls = occurrences(query.sql(), "getLowIdForTime(");
            Assertions.assertTrue(calls > 0, query.sql());
            Assertions.assertEquals(calls, occurrences(query.sql(), "getLowIdForTime(least(cast(:"), query.sql());
            Assertions.assertEquals(calls, occurrences(query.sql(), "sysdate - interval '5' minute)"), query.sql());
        }
    }

    @Test
    void theNextPageStartsBelowTheLastOrderOfThePreviousOne() {
        repository.findOrderIds(filter(Instant.parse("2026-09-01T00:00:00Z"), NOW), 175600L, 26);

        Captured query = capturedQueries().get(0);
        Assertions.assertTrue(query.sql().contains("o.id < :before_order_id"));
        Assertions.assertEquals(175600L, query.params().getValue("before_order_id"));
        Assertions.assertEquals(26, query.params().getValue("limit"));
        Assertions.assertTrue(query.sql().contains("order by o.id desc"));
    }

    // Карточка открывается по номеру без периода: окна по операциям у неё нет, история полная.
    @Test
    void theOrderCardReadsTheWholeHistory() {
        repository.findRows(List.of(175533L), MERCHANTS, null);

        Assertions.assertFalse(capturedQueries().get(0).sql().contains(":operations_from"));
    }

    @Test
    void anEmptyPage_doesNotGoToTheGateway() {
        Assertions.assertTrue(repository.findRows(List.of(), MERCHANTS, NOW).isEmpty());
        verifyNoInteractions(jdbc);
    }

    private static EcomTransactionFilter filter(Instant from, Instant to) {
        return new EcomTransactionFilter(MERCHANTS, from, to, null, null, null, null);
    }

    private record Captured(String sql, MapSqlParameterSource params) {
    }

    private static int occurrences(String text, String fragment) {
        int count = 0;
        for (int at = text.indexOf(fragment); at >= 0; at = text.indexOf(fragment, at + 1)) {
            count++;
        }
        return count;
    }

    // Сначала запросы с RowMapper в порядке вызова, затем потоковые.
    private List<Captured> capturedQueries() {
        List<Captured> captured = new ArrayList<>();
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<SqlParameterSource> params = ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbc, atLeast(0)).query(sql.capture(), params.capture(), any(RowMapper.class));
        verify(jdbc, atLeast(0)).query(sql.capture(), params.capture(), any(RowCallbackHandler.class));
        for (int i = 0; i < sql.getAllValues().size(); i++) {
            captured.add(new Captured(sql.getAllValues().get(i), (MapSqlParameterSource) params.getAllValues().get(i)));
        }
        return captured;
    }
}
