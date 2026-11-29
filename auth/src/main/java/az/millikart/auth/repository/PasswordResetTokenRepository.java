package az.millikart.auth.repository;

import az.millikart.auth.domain.PasswordResetToken;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface PasswordResetTokenRepository extends JpaRepository<PasswordResetToken, UUID> {

    Optional<PasswordResetToken> findByTokenHash(String tokenHash);

    // Условный UPDATE: 0 строк — ссылку уже израсходовал встречный запрос или она истекла, пароль по ней не
    // меняется. Без clearAutomatically: правки пользователя в той же транзакции остаются в сессии.
    @Modifying(flushAutomatically = true)
    @Query("UPDATE PasswordResetToken t SET t.usedAt = :now WHERE t.id = :id AND t.usedAt IS NULL AND t.expiresAt > :now")
    int markUsedIfLive(@Param("id") UUID id, @Param("now") Instant now);

    // Новый запрос и смена пароля гасят прежние ссылки пользователя.
    @Modifying(flushAutomatically = true)
    @Query("UPDATE PasswordResetToken t SET t.usedAt = :now WHERE t.userId = :userId AND t.usedAt IS NULL")
    int voidAllOfUser(@Param("userId") UUID userId, @Param("now") Instant now);

    // Гигиена: истёкшая ссылка и так отвергается.
    @Modifying(flushAutomatically = true)
    @Query("DELETE FROM PasswordResetToken t WHERE t.expiresAt < :now")
    int deleteAllExpiredBefore(@Param("now") Instant now);
}
