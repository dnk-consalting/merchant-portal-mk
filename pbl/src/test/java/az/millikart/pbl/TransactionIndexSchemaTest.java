package az.millikart.pbl;

import az.millikart.common.testing.PostgresIntegrationTest;
import az.millikart.pbl.provider.StubAcquirerConfig;
import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

// Смотрим саму схему: Liquibase может отметить пропущенную миграцию как выполненную. В H2 схема другая, нужна
// PostgreSQL.
@PostgresIntegrationTest
@Import(StubAcquirerConfig.class)
public class TransactionIndexSchemaTest {

    @Autowired
    private DataSource dataSource;

    @Test
    public void transactionIndexes_existAfterMigration() throws Exception {
        Map<String, List<String>> columnsByIndex = new HashMap<>();
        Map<String, List<String>> orderingByIndex = new HashMap<>();
        readIndexes("transactions", columnsByIndex, orderingByIndex);

        assertThat(columnsByIndex.get("idx_transactions_link_status"))
                .as("attempt counting index (link_id, status)")
                .containsExactly("link_id", "status");
        assertThat(columnsByIndex.get("idx_transactions_link_created"))
                .as("attempts of one link, newest first (link_id, created_at desc)")
                .containsExactly("link_id", "created_at");
        assertThat(columnsByIndex.get("idx_transactions_status_created"))
                .as("reconciliation sweep index (status, created_at)")
                .containsExactly("status", "created_at");

        assertThat(orderingByIndex.get("idx_transactions_link_created").get(1))
                .as("created_at must be descending in the link index")
                .isEqualTo("D");
        assertThat(orderingByIndex.get("idx_transactions_status_created").get(1))
                .as("created_at must be ascending in the reconciliation index — the sweep drains oldest first")
                .isEqualTo("A");
    }

    // Без этих индексов запросы читают всю таблицу, а на тестовых данных это незаметно.
    @Test
    public void linkDashboardAndRefundIndexes_existAfterMigration() throws Exception {
        Map<String, List<String>> columnsByIndex = new HashMap<>();
        for (String table : List.of("payment_links", "transactions", "transaction_refunds")) {
            readIndexes(table, columnsByIndex, new HashMap<>());
        }

        assertThat(columnsByIndex.get("idx_payment_links_term_status")).containsExactly("terminal_id", "status");
        assertThat(columnsByIndex.get("idx_payment_links_status_expires")).containsExactly("status", "expires_at");
        assertThat(columnsByIndex.get("idx_transactions_provider_order")).containsExactly("provider_order_id");
        assertThat(columnsByIndex.get("idx_transactions_created")).containsExactly("created_at");
        assertThat(columnsByIndex.get("idx_transaction_refunds_refunded_at")).containsExactly("refunded_at");
        assertThat(columnsByIndex.get("idx_transaction_refunds_transaction")).containsExactly("transaction_id");
    }

    // Без индекса каждый вход на публичную страницу читал бы всю таблицу. Уникальный, потому что строка должна быть
    // одна.
    @Test
    public void ridByMerchantIndex_existsAndIsUnique() throws Exception {
        Map<String, List<String>> uniqueIndexes = new HashMap<>();
        try (Connection connection = dataSource.getConnection();
             ResultSet indexInfo = connection.getMetaData().getIndexInfo(null, null, "transactions", true, false)) {
            while (indexInfo.next()) {
                String indexName = indexInfo.getString("INDEX_NAME");
                String columnName = indexInfo.getString("COLUMN_NAME");
                if (indexName != null && columnName != null) {
                    uniqueIndexes.computeIfAbsent(indexName.toLowerCase(Locale.ROOT), k -> new ArrayList<>())
                            .add(columnName.toLowerCase(Locale.ROOT));
                }
            }
        }

        assertThat(uniqueIndexes.get("idx_transactions_rid_by_merchant")).containsExactly("rid_by_merchant");
    }

    // Колонки приходят в порядке индекса. Имя таблицы — строчными буквами, как его хранит PostgreSQL.
    private void readIndexes(String table, Map<String, List<String>> columnsByIndex,
                             Map<String, List<String>> orderingByIndex) throws Exception {
        try (Connection connection = dataSource.getConnection();
             ResultSet indexInfo = connection.getMetaData().getIndexInfo(null, null, table, false, false)) {
            while (indexInfo.next()) {
                String indexName = indexInfo.getString("INDEX_NAME");
                String columnName = indexInfo.getString("COLUMN_NAME");
                if (indexName == null || columnName == null) {
                    continue;
                }
                String key = indexName.toLowerCase(Locale.ROOT);
                columnsByIndex.computeIfAbsent(key, k -> new ArrayList<>())
                        .add(columnName.toLowerCase(Locale.ROOT));
                orderingByIndex.computeIfAbsent(key, k -> new ArrayList<>())
                        .add(indexInfo.getString("ASC_OR_DESC"));
            }
        }
    }
}
