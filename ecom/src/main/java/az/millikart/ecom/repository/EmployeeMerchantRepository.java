package az.millikart.ecom.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Repository;

// Таблицы чужие, поэтому нативный запрос, а не сущность.
@Repository
public class EmployeeMerchantRepository {

    @PersistenceContext
    private EntityManager entityManager;

    // Только терминалы его компании. Если userId не UUID, список пуст, а не «вся компания».
    public List<String> assignedMerchantRids(String userId, String companyId) {
        UUID id = parse(userId);
        if (id == null || companyId == null) {
            return List.of();
        }
        List<?> rows = entityManager.createNativeQuery(
                        "SELECT t.merchant_rid FROM user_terminals ut JOIN terminals t ON t.id = ut.terminal_id "
                                + "WHERE ut.user_id = :userId AND t.company_id = :companyId AND t.merchant_rid IS NOT NULL")
                .setParameter("userId", id)
                .setParameter("companyId", companyId)
                .getResultList();
        return rows.stream().filter(Objects::nonNull).map(String::valueOf).distinct().toList();
    }

    private static UUID parse(String value) {
        if (value == null) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
