package az.millikart.ecom.repository;

import az.millikart.ecom.config.TxpgDataSourceConfig;
import az.millikart.ecom.config.TxpgProperties;
import az.millikart.ecom.service.ProviderTerminalSource;
import java.util.List;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

// Только активные логины и терминалы: пропавший отсюда через три опроса гаснет у нас вместе со ссылками. По
// terminalpmo не фильтруем.
@Repository
public class TxpgProviderTerminalSource implements ProviderTerminalSource {

    private final NamedParameterJdbcTemplate jdbc;
    private final TxpgProperties properties;

    public TxpgProviderTerminalSource(@Qualifier(TxpgDataSourceConfig.TXPG_JDBC) NamedParameterJdbcTemplate jdbc,
                                      TxpgProperties properties) {
        this.jdbc = jdbc;
        this.properties = properties;
    }

    // Ключ — merchant.rid, по нему выписка находит заказы. Только TerminalSys: с логином TerminalUser мерчант стал бы
    // неоднозначным.
    @Override
    public List<ProviderTerminalRow> fetchActive() {
        String sql = """
                select m.rid   rid,
                       m.title title,
                       l.login login,
                       t.rid   terminal_rid
                  from %1$s.login l
                  join %1$s.terminal    t  on t.id = l.terminalid
                  join %1$s.terminalpmo tp on tp.terminalid = t.id
                  join %1$s.merchant    m  on m.id = t.merchantid
                 where l.ownerkind = 'TerminalSys'
                   and l.status = 'Active'
                   and t.status = 'Active'
                 order by m.rid, l.login
                """.formatted(properties.getSchema());

        return jdbc.query(sql, new MapSqlParameterSource() , (rs, rowNum) -> new ProviderTerminalRow(
                rs.getString("rid"),
                rs.getString("title"),
                rs.getString("login"),
                rs.getString("terminal_rid")
        ));
    }
}
