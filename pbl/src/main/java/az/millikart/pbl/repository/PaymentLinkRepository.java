package az.millikart.pbl.repository;

import az.millikart.pbl.domain.PaymentLink;
import az.millikart.pbl.domain.PaymentLinkStatus;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import org.springframework.data.jpa.repository.Modifying;

@Repository
public interface PaymentLinkRepository extends JpaRepository<PaymentLink, UUID> {

    // Замок на открытие и денежные операции, только внутри транзакции. NOWAIT: очередь ждущих заняла бы соединения
    // пула.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "0"))
    Optional<PaymentLink> findWithLockById(UUID id);

    // Ждущий замок — только для записи итога: деньги уже ушли, отказывать поздно.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT pl FROM PaymentLink pl WHERE pl.id = :id")
    Optional<PaymentLink> findWithWaitingLockById(@Param("id") UUID id);

    @Query("""
            SELECT pl FROM PaymentLink pl
            WHERE (:terminal IS NULL OR pl.terminalId = :terminal)
              AND (:ignoreAllowedTerminals = true OR pl.terminalId IN :allowedTerminals)
              AND (:status IS NULL OR pl.status = :status)
            """)
    Page<PaymentLink> search(@Param("terminal") Integer terminal,
                             @Param("allowedTerminals") java.util.Collection<Integer> allowedTerminals,
                             @Param("ignoreAllowedTerminals") boolean ignoreAllowedTerminals,
                             @Param("status") PaymentLinkStatus status,
                             Pageable pageable);

    Optional<PaymentLink> findByApiClientIdAndIdempotencyKey(UUID apiClientId, String idempotencyKey);

    // Ссылки клиента внешнего API: только созданные им и только на его терминалах. С пустым списком терминалов не
    // вызывать: IN () — ошибка SQL.
    @Query("""
            SELECT pl FROM PaymentLink pl
            WHERE pl.apiClientId = :apiClientId
              AND pl.terminalId IN :terminals
              AND (:terminal IS NULL OR pl.terminalId = :terminal)
              AND (:status IS NULL OR pl.status = :status)
              AND (cast(:merchantOrderId as string) IS NULL OR pl.merchantOrderId = :merchantOrderId)
            """)
    Page<PaymentLink> searchOfApiClient(@Param("apiClientId") UUID apiClientId,
                                        @Param("terminals") java.util.Collection<Integer> terminals,
                                        @Param("terminal") Integer terminal,
                                        @Param("status") PaymentLinkStatus status,
                                        @Param("merchantOrderId") String merchantOrderId,
                                        Pageable pageable);

    // Компания нужна для записи в журнал.
    interface ExpiringLink {
        java.util.UUID getId();

        String getCompanyId();
    }

    @Query("SELECT pl.id AS id, t.companyId AS companyId FROM PaymentLink pl, Terminal t WHERE t.id = pl.terminalId "
            + "AND pl.status = az.millikart.pbl.domain.PaymentLinkStatus.ACTIVE AND pl.expiresAt IS NOT NULL AND pl.expiresAt < :now")
    java.util.List<ExpiringLink> findExpiring(@Param("now") java.time.Instant now);

    // version растёт, чтобы старая копия не вернула ACTIVE. Условия повторены: ссылку могли оплатить или отменить
    // после выборки.
    @Modifying
    @Query("UPDATE PaymentLink pl SET pl.status = az.millikart.pbl.domain.PaymentLinkStatus.EXPIRED, "
            + "pl.version = COALESCE(pl.version, 0) + 1 "
            + "WHERE pl.id IN :ids AND pl.status = az.millikart.pbl.domain.PaymentLinkStatus.ACTIVE "
            + "AND pl.expiresAt IS NOT NULL AND pl.expiresAt < :now")
    int expireLinks(@Param("ids") java.util.Collection<java.util.UUID> ids, @Param("now") java.time.Instant now);

    @Query("SELECT pl.id FROM PaymentLink pl WHERE pl.id IN :ids "
            + "AND pl.status = az.millikart.pbl.domain.PaymentLinkStatus.EXPIRED")
    java.util.List<java.util.UUID> findExpiredAmong(@Param("ids") java.util.Collection<java.util.UUID> ids);
}
