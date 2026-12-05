package az.millikart.auth.repository;

import az.millikart.auth.domain.RefreshToken;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

// Обновление и отзыв токенов идут одновременно: второй должен видеть изменения первого.
@Repository
public interface RefreshTokenRepository extends JpaRepository<RefreshToken, UUID> {

    Optional<RefreshToken> findByTokenHash(String tokenHash);

    List<RefreshToken> findAllByUserId(UUID userId);

    // Звать перед массовым отзывом: иначе токен, выпущенный параллельным refresh, останется живым.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM RefreshToken t WHERE t.familyId = :familyId")
    List<RefreshToken> lockFamily(@Param("familyId") UUID familyId);

    // Как lockFamily, но для всех сессий пользователя.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM RefreshToken t WHERE t.userId = :userId")
    List<RefreshToken> lockAllForUser(@Param("userId") UUID userId);

    // Не заменять на save: он затрёт отзыв, и сессия оживёт. COALESCE хранит время первой замены: иначе украденный
    // токен живёт дольше.
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE RefreshToken t SET t.rotatedAt = COALESCE(t.rotatedAt, :now) "
            + "WHERE t.id = :id AND t.revokedAt IS NULL")
    int markRotatedIfLive(@Param("id") UUID id, @Param("now") Instant now);

    // Отзыв одним UPDATE не зависит от загруженных строк. clearAutomatically убирает строки, прочитанные в lockFamily.
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE RefreshToken t SET t.revokedAt = :now WHERE t.familyId = :familyId AND t.revokedAt IS NULL")
    int revokeFamily(@Param("familyId") UUID familyId, @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE RefreshToken t SET t.revokedAt = :now WHERE t.userId = :userId AND t.revokedAt IS NULL")
    int revokeAllForUser(@Param("userId") UUID userId, @Param("now") Instant now);

    // Только чистка таблицы: истёкший токен и так не принимается.
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM RefreshToken t WHERE t.expiresAt < :now")
    int deleteAllExpiredBefore(@Param("now") Instant now);
}
