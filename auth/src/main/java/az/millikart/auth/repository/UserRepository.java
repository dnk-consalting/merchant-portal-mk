package az.millikart.auth.repository;

import az.millikart.auth.domain.User;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface UserRepository extends JpaRepository<User, UUID> {
    Optional<User> findByUsername(String username);

    List<User> findByStatusAndLastActivityAtBefore(String status, Instant threshold);

    // Без замка параллельные попытки теряют счёт неудач. Вторую попытку в тот же логин раньше отсекает
    // LoginRateLimiter: иначе она ждала бы замок с занятым соединением.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM User u WHERE u.username = :username")
    Optional<User> findForLoginByUsername(@Param("username") String username);

    // Читать только логин, не сущность: иначе счётчик неудач возьмётся из данных, прочитанных до замка.
    @Query("SELECT u.username FROM User u WHERE u.id = :id")
    Optional<String> findUsernameById(@Param("id") UUID id);

    // LEFT JOIN ради админов без компании, id в сортировке — чтобы страницы не пересекались. Без ESCAPE у LIKE ввод
    // «%» вернёт всю таблицу.
    @Query(value = """
            SELECT u.* FROM users u
            LEFT JOIN companies c ON c.id = u.company_id
            WHERE u.status <> 'DELETED'
              AND (:companyId IS NULL OR u.company_id = :companyId)
              AND (:role IS NULL OR u.role = :role)
              AND (:search IS NULL
                   OR lower(u.username) LIKE lower(:search) ESCAPE '!'
                   OR lower(u.full_name) LIKE lower(:search) ESCAPE '!'
                   OR lower(u.company_id) LIKE lower(:search) ESCAPE '!'
                   OR lower(c.name) LIKE lower(:search) ESCAPE '!')
            ORDER BY u.username , u.id
            """,
            countQuery = """
            SELECT count(*) FROM users u
            LEFT JOIN companies c ON c.id = u.company_id
            WHERE u.status <> 'DELETED'
              AND (:companyId IS NULL OR u.company_id = :companyId)
              AND (:role IS NULL OR u.role = :role)
              AND (:search IS NULL
                   OR lower(u.username) LIKE lower(:search) ESCAPE '!'
                   OR lower(u.full_name) LIKE lower(:search) ESCAPE '!'
                   OR lower(u.company_id) LIKE lower(:search) ESCAPE '!'
                   OR lower(c.name) LIKE lower(:search) ESCAPE '!')
            """,
            nativeQuery = true)
    Page<User> search(@Param("companyId") String companyId,
                      @Param("role") String role,
                      @Param("search") String search,
                      Pageable pageable);
}
