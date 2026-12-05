package az.millikart.ecom.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Repository;

// Таблица чужая: нативный запрос, а не сущность, иначе старт ecom зависел бы от неё.
@Repository
public class CompanyLoginRepository {

    @PersistenceContext
    private EntityManager entityManager;

    public List<String> providerLoginOf(String companyId) {
        return logins(entityManager
                .createNativeQuery("SELECT provider_login FROM companies WHERE id = :id AND provider_login IS NOT NULL")
                .setParameter("id", companyId)
                .getResultList());
    }

    // Удалённые компании тоже: история их мерчантов остаётся.
    public List<String> allProviderLogins() {
        return logins(entityManager
                .createNativeQuery("SELECT provider_login FROM companies WHERE provider_login IS NOT NULL")
                .getResultList());
    }

    private static List<String> logins(List<?> rows) {
        return rows.stream().filter(Objects::nonNull).map(String::valueOf).toList();
    }
}
