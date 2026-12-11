package az.millikart.pbl.repository;

import az.millikart.pbl.domain.Transaction;
import az.millikart.pbl.domain.TransactionStatus;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public interface TransactionRepository extends JpaRepository<Transaction, UUID> {

    // Только id, а не сущность: загруженная до замка транзакция осталась бы в сессии устаревшей.
    @Query("SELECT t.link.id FROM Transaction t WHERE t.id = :id")
    Optional<UUID> findLinkIdById(@Param("id") UUID id);

    @Query("SELECT t.link.terminalId FROM Transaction t WHERE t.id = :id")
    Optional<Integer> findTerminalIdById(@Param("id") UUID id);

    @Query("SELECT t.id FROM Transaction t WHERE t.providerOrderId = :providerOrderId")
    Optional<UUID> findIdByProviderOrderId(@Param("providerOrderId") String providerOrderId);

    // Ключ публичной страницы — случайный ridByMerchant: его не подобрать, в отличие от номера заказа.
    @Query("SELECT t.id FROM Transaction t WHERE t.ridByMerchant = :ridByMerchant")
    Optional<UUID> findIdByRidByMerchant(@Param("ridByMerchant") UUID ridByMerchant);

    // Использования ссылки считать только здесь. Счёт по одному статусу не заводить: возврат освободил бы место в
    // лимите.
    long countByLinkIdAndStatusIn(UUID linkId, Collection<TransactionStatus> statuses);

    boolean existsByLinkIdAndStatusIn(UUID linkId, Collection<TransactionStatus> statuses);
    Optional<Transaction> findFirstByLinkIdAndStatusInOrderByCreatedAtDesc(UUID linkId, Collection<TransactionStatus> statuses);
    List<Transaction> findByLinkIdAndStatusInAndCreatedAtAfterOrderByCreatedAtDesc(
            UUID linkId, Collection<TransactionStatus> statuses, Instant createdAfter);
    java.util.List<Transaction> findByLinkIdOrderByCreatedAtDesc(UUID linkId);

    // Страницами: у многоразовой ссылки попыток может быть много.
    Page<Transaction> findByLinkId(UUID linkId, Pageable pageable);

    Page<Transaction> findByLinkIdAndStatus(UUID linkId, TransactionStatus status, Pageable pageable);

    // Ссылку грузить сразу: иначе будет запрос на каждую строку.
    @EntityGraph(attributePaths = "link")
    Page<Transaction> findAllBy(Pageable pageable);

    @EntityGraph(attributePaths = "link")
    Page<Transaction> findByLink_TerminalIdIn(Collection<Integer> terminalIds, Pageable pageable);

    // Сначала давно не опрошенные: иначе строки, которые сверка закрыть не может, займут весь пакет.
    @EntityGraph(attributePaths = "link")
    @Query("SELECT t FROM Transaction t WHERE t.status = :status "
            + "AND t.createdAt BETWEEN :createdAfter AND :createdBefore "
            + "ORDER BY t.lastReconciledAt ASC NULLS FIRST, t.createdAt ASC, t.id ASC")
    List<Transaction> findReconciliationBatch(@Param("status") TransactionStatus status,
                                              @Param("createdAfter") Instant createdAfter,
                                              @Param("createdBefore") Instant createdBefore,
                                              Pageable pageable);

    // Своя транзакция обязательна: иначе замок строк держался бы до конца прохода, и сверка ждала бы сама себя.
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Modifying
    @Query("UPDATE Transaction t SET t.lastReconciledAt = :at WHERE t.id IN :ids")
    int markTakenForReconciliation(@Param("ids") Collection<UUID> ids, @Param("at") Instant at);

    // Один запрос на страницу ссылок. С пустым списком не вызывать: IN () — ошибка SQL.
    @Query("""
            SELECT t.link.id, MAX(t.createdAt) FROM Transaction t
            WHERE t.link.id IN :linkIds AND t.status IN :statuses
            GROUP BY t.link.id
            """)
    List<Object[]> findLastPaidAtByLinkIds(@Param("linkIds") Collection<UUID> linkIds,
                                           @Param("statuses") Collection<TransactionStatus> statuses);

    // Сколько старых PENDING осталось без решения.
    long countByStatusAndCreatedAtBefore(TransactionStatus status, Instant createdBefore);

    // Считать запросом, а не по сущностям: в сессии остались бы устаревшие копии.
    long countByIdInAndStatus(Collection<UUID> ids, TransactionStatus status);
}
