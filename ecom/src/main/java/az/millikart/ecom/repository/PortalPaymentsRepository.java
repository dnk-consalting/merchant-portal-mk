package az.millikart.ecom.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;

// Данные портала для заказа выписки. Таблицы чужие, поэтому нативные запросы, а не сущности.
@Repository
public class PortalPaymentsRepository {

    @PersistenceContext
    private EntityManager entityManager;

    private final SharedTables sharedTables;

    public PortalPaymentsRepository(SharedTables sharedTables) {
        this.sharedTables = sharedTables;
    }

    // У терминала без компании companyId — null.
    public record PortalTerminal(Integer terminalId, String companyId) {
    }

    public Optional<PortalTerminal> terminalOfMerchant(String merchantRid) {
        if (merchantRid == null) {
            return Optional.empty();
        }
        List<?> rows = entityManager
                .createNativeQuery("SELECT id, company_id FROM terminals WHERE merchant_rid = :rid")
                .setParameter("rid", merchantRid)
                .getResultList();
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        Object[] row = (Object[]) rows.get(0);
        return Optional.of(new PortalTerminal(((Number) row[0]).intValue(), row[1] != null ? String.valueOf(row[1]) : null));
    }

    // Пароль здесь зашифрован.
    public record StoredCredentials(String login, String encryptedPassword) {
        @Override
        public String toString() {
            return "StoredCredentials[login=" + login + ", encryptedPassword=********]";
        }
    }

    public Optional<StoredCredentials> credentialsOf(String companyId) {
        if (companyId == null) {
            return Optional.empty();
        }
        List<?> rows = entityManager
                .createNativeQuery("SELECT provider_login, provider_password FROM companies WHERE id = :id")
                .setParameter("id", companyId)
                .getResultList();
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        Object[] row = (Object[]) rows.get(0);
        return notBlank(row[0]) && notBlank(row[1])
                ? Optional.of(new StoredCredentials(String.valueOf(row[0]), String.valueOf(row[1])))
                : Optional.empty();
    }

    // Только проверка, что логин и пароль есть, без расшифровки.
    public boolean hasProviderCredentials(String companyId) {
        return credentialsOf(companyId).isPresent();
    }

    // Таблицы нет, пока pbl не запускали на этой базе: тогда и заказов портала нет.
    public Optional<UUID> portalTransactionOf(String providerOrderId) {
        if (providerOrderId == null || sharedTables.missing("transactions")) {
            return Optional.empty();
        }
        List<?> rows = entityManager
                .createNativeQuery("SELECT id FROM transactions WHERE provider_order_id = :id")
                .setParameter("id", providerOrderId)
                .getResultList();
        return rows.isEmpty() ? Optional.empty() : Optional.of(UUID.fromString(String.valueOf(rows.get(0))));
    }

    private static boolean notBlank(Object value) {
        return value != null && !String.valueOf(value).isBlank();
    }
}
