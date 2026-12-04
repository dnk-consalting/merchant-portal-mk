package az.millikart.auth.repository;

import az.millikart.auth.domain.MfaChallenge;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface MfaChallengeRepository extends JpaRepository<MfaChallenge, UUID> {

    Optional<MfaChallenge> findByTokenHash(String tokenHash);

    // 0 строк — шаг использован или истёк: сессию не выдавать. clearAutomatically не ставить: правки пользователя в
    // этой транзакции не сохранятся.
    @Modifying(flushAutomatically = true)
    @Query("UPDATE MfaChallenge c SET c.usedAt = :now WHERE c.id = :id AND c.usedAt IS NULL AND c.expiresAt > :now")
    int markUsedIfLive(@Param("id") UUID id, @Param("now") Instant now);

    // После сброса фактора или смены пароля начатый вход завершить нельзя.
    @Modifying(flushAutomatically = true)
    @Query("DELETE FROM MfaChallenge c WHERE c.userId = :userId")
    int deleteAllByUserId(@Param("userId") UUID userId);

    // Только чистка таблицы: истёкший шаг и так не принимается.
    @Modifying(flushAutomatically = true)
    @Query("DELETE FROM MfaChallenge c WHERE c.expiresAt < :now")
    int deleteAllExpiredBefore(@Param("now") Instant now);
}
