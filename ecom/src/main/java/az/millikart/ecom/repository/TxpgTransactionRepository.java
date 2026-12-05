package az.millikart.ecom.repository;

import az.millikart.ecom.config.TxpgDataSourceConfig;
import az.millikart.ecom.config.TxpgProperties;
import az.millikart.ecom.dto.EcomTransactionFilter;
import az.millikart.ecom.service.EcomOperationKind;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

// Колонки — только из SQL провайдера: несуществующая уронит всю выписку. o.password не выбирать никогда.
@Repository
public class TxpgTransactionRepository {

    // Перечислены незавершённые, чтобы заказ с незнакомым статусом не пропал. Authorized не добавлять: холд должен
    // быть виден, его списывают из карточки.
    public static final List<String> UNFINISHED_ORDER_STATUSES = List.of("Preparing", "Expired");

    // Неоплаченный заказ закрывается через 10 минут, поэтому операции ищем не дальше суток после конца периода.
    static final Duration FIRST_OPERATION_LAG = Duration.ofDays(1);

    private static final String COLUMNS = """
            select o.id             order_id,
                   o.ridbymerchant  rid_by_merchant,
                   o.status         order_status,
                   o.prevstatus     order_prev_status,
                   o.description    description,
                   o.amt            order_amount,
                   o.ccy            order_ccy,
                   o.createtime     order_created,
                   m.rid            merchant_rid,
                   m.title          merchant_title,
                   tr.ridbyacq      tran_id,
                   tr.rrn           rrn,
                   tr.origtime      tran_time,
                   tr.pmoresultcode result_code,
                   tr.tranamt       tran_amount,
                   tr.clearamt      clear_amount,
                   tr.tranccy       tran_ccy,
                   tr.trantype      tran_type,
                   tr.phase         phase,
                   tr.voidkind      void_kind,
                   tr.authkind      auth_kind,
            """;

    private final NamedParameterJdbcTemplate jdbc;
    private final TxpgProperties properties;
    private final Clock clock;
    private final RowMapper<TxpgStatementRow> rowMapper = this::mapRow;

    @Autowired
    public TxpgTransactionRepository(@Qualifier(TxpgDataSourceConfig.TXPG_JDBC) NamedParameterJdbcTemplate jdbc,
                                     TxpgProperties properties) {
        this(jdbc, properties, Clock.systemUTC());
    }

    TxpgTransactionRepository(NamedParameterJdbcTemplate jdbc, TxpgProperties properties, Clock clock) {
        this.jdbc = jdbc;
        this.properties = properties;
        this.clock = clock;
    }

    // Только номера заказов: вместе с операциями на странице было бы N операций, а не N заказов.
    public List<Long> findOrderIds(EcomTransactionFilter filter, Long beforeOrderId, int limit) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        StringBuilder sql = new StringBuilder(periodOrders(filter, params));
        if (filter.minAmount() != null) {
            sql.append("   and o.amt >= :min_amount\n");
            params.addValue("min_amount", filter.minAmount());
        }
        if (filter.maxAmount() != null) {
            sql.append("   and o.amt <= :max_amount\n");
            params.addValue("max_amount", filter.maxAmount());
        }
        if (filter.query() != null) {
            // Только точное совпадение: LIKE '%...%' прочитает все операции шлюза.
            sql.append("   and (to_char(o.id) = :query or o.ridbymerchant = :query or tr.rrn = :query)\n");
            params.addValue("query", filter.query());
        }
        if (beforeOrderId != null) {
            sql.append("   and o.id < :before_order_id\n");
            params.addValue("before_order_id", beforeOrderId);
        }
        sql.append(" group by o.id\n order by o.id desc\n fetch first :limit rows only");
        params.addValue("limit", limit);
        return jdbc.query(sql.toString(), params, (rs, rowNum) -> rs.getLong("order_id"));
    }

    // Вся история заказа, даже после конца периода. Права и отсев незавершённых повторены: номер приходит и из адреса
    // страницы.
    public List<TxpgStatementRow> findRows(List<Long> orderIds, List<String> merchantRids, Instant operationsFrom) {
        if (orderIds.isEmpty()) {
            return List.of();
        }
        String schema = properties.getSchema();
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("order_ids", orderIds)
                .addValue("merchant_rids", merchantRids)
                .addValue("unfinished_statuses", UNFINISHED_ORDER_STATUSES);
        // Токен — подзапросом: если покупатель пробовал две карты, join задвоит операции.
        StringBuilder sql = new StringBuilder(COLUMNS).append("""
                       tk.displayname   card_mask
                  from %1$s.order_ o
                  join %1$s.tran    tr on tr.orderid = o.id
                  join %1$s.merchant m on m.id = o.merchantid and m.id = tr.merchantid
                  left join (select orderid, max(displayname) displayname
                               from %1$s.token
                              where orderid in (:order_ids)
                              group by orderid) tk on tk.orderid = o.id
                 where o.id in (:order_ids)
                """.formatted(schema)).append(merchantScope()).append(finishedOrdersOnly());
        if (operationsFrom != null) {
            sql.append("   and tr.id >= ").append(lowIdForTime("operations_from")).append('\n');
            params.addValue("operations_from", local(operationsFrom));
        }
        sql.append(" order by o.id desc, tr.origtime, tr.ridbyacq");
        return jdbc.query(sql.toString(), params, rowMapper);
    }

    // Итоги считаются теми же правилами, что страница. Второй набор правил в SQL не заводить.
    public void streamPeriodRows(EcomTransactionFilter filter, Consumer<TxpgStatementRow> sink) {
        String schema = properties.getSchema();
        MapSqlParameterSource params = new MapSqlParameterSource();
        String sql = COLUMNS + """
                       null             card_mask
                  from %1$s.order_ o
                  join %1$s.tran    tr on tr.orderid = o.id
                  join %1$s.merchant m on m.id = o.merchantid and m.id = tr.merchantid
                 where o.id in (
                """.formatted(schema)
                + periodOrders(filter, params)
                + "       )\n"
                + merchantScope()
                + "   and tr.id >= " + lowIdForTime("date_from") + "\n"
                + " order by o.id desc, tr.origtime, tr.ridbyacq\n";
        jdbc.query(sql, params, (RowCallbackHandler) rs -> sink.accept(mapRow(rs, 0)));
    }

    // Период — по дате создания заказа. Окно по tran.id сужает поиск: id растёт со временем.
    private String periodOrders(EcomTransactionFilter filter, MapSqlParameterSource params) {
        String schema = properties.getSchema();
        StringBuilder sql = new StringBuilder("""
                select o.id order_id
                  from %1$s.tran tr
                  join %1$s.order_   o on o.id = tr.orderid
                  join %1$s.merchant m on m.id = o.merchantid and m.id = tr.merchantid
                """.formatted(schema))
                .append(" where tr.id >= ").append(lowIdForTime("date_from")).append('\n');
        // Верхняя граница — только у прошедших периодов: у текущего она отрезала бы последние минуты.
        Instant scanTo = filter.dateTo().plus(FIRST_OPERATION_LAG);
        if (scanTo.isBefore(clock.instant())) {
            sql.append("   and tr.id < ").append(lowIdForTime("scan_to")).append('\n');
            params.addValue("scan_to", local(scanTo));
        }
        sql.append(merchantScope());
        if (filter.paymentType() != null) {
            // Тип оплаты отбираем при выборе заказов, чтобы фильтр работал и на странице, и в итогах.
            sql.append("   and exists (select 1 from %1$s.tran pt where pt.orderid = o.id and (%2$s))\n"
                    .formatted(schema, anyOf("pt", filter.paymentType().signs())));
        }
        sql.append("""
                   and o.createtime >= :date_from
                   and o.createtime <  :date_to
                """).append(finishedOrdersOnly());
        params.addValue("date_from", local(filter.dateFrom()))
                .addValue("date_to", local(filter.dateTo()))
                .addValue("merchant_rids", filter.merchantRids())
                .addValue("unfinished_statuses", UNFINISHED_ORDER_STATUSES);
        return sql.toString();
    }

    // Мерчанта проверять и у заказа, и у операции: иначе в заказ попадёт чужая операция.
    private static String merchantScope() {
        return "   and m.rid in (:merchant_rids)\n";
    }

    // getLowIdForTime не работает с будущим временем, а наши часы могут спешить. Поэтому время ограничено часами базы.
    private String lowIdForTime(String parameter) {
        return "(select %s.RDX_Action.getLowIdForTime(least(cast(:%s as date), sysdate - interval '5' minute)) from dual)"
                .formatted(properties.getSchema(), parameter);
    }

    // is null обязателен: для пустого статуса NOT IN не истина, и заказ пропал бы из выписки.
    private static String finishedOrdersOnly() {
        return "   and (o.status is null or o.status not in (:unfinished_statuses))\n";
    }

    // Наружу — только последние 4 цифры карты: первые шесть выдают банк. Маска незнакомой формы — null, а не её кусок.
    static String lastFourOnly(String providerMask) {
        if (providerMask == null || providerMask.length() < 4) {
            return null;
        }
        String tail = providerMask.substring(providerMask.length() - 4);
        return tail.chars().allMatch(c -> c >= '0' && c <= '9') ? "*" + tail : null;
    }

    // В текст запроса можно подставлять только эти константы, но не ввод пользователя.
    static String anyOf(String alias, List<EcomOperationKind.TypePhase> signs) {
        return signs.stream()
                .map(sign -> "(%1$s.trantype = '%2$s' and %1$s.phase = '%3$s')".formatted(alias, sign.type(), sign.phase()))
                .collect(Collectors.joining(" or "));
    }

    private TxpgStatementRow mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new TxpgStatementRow(
                rs.getString("order_id"),
                rs.getString("rid_by_merchant"),
                rs.getString("order_status"),
                rs.getString("order_prev_status"),
                rs.getString("description"),
                rs.getBigDecimal("order_amount"),
                rs.getString("order_ccy"),
                instant(rs, "order_created"),
                rs.getString("merchant_rid"),
                rs.getString("merchant_title"),
                lastFourOnly(rs.getString("card_mask")),
                rs.getString("tran_id"),
                rs.getString("rrn"),
                instant(rs, "tran_time"),
                rs.getString("result_code"),
                rs.getBigDecimal("tran_amount"),
                rs.getBigDecimal("clear_amount"),
                rs.getString("tran_ccy"),
                rs.getString("tran_type"),
                rs.getString("phase"),
                rs.getString("void_kind"),
                rs.getString("auth_kind"));
    }

    // Шлюз хранит местное время, поэтому и в параметры идёт оно: Instant сдвинул бы период.
    private LocalDateTime local(Instant value) {
        return LocalDateTime.ofInstant(value, properties.getZone());
    }

    private Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value != null ? value.toLocalDateTime().atZone(properties.getZone()).toInstant() : null;
    }
}
