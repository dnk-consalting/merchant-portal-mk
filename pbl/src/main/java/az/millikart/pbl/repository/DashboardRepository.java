package az.millikart.pbl.repository;

import az.millikart.pbl.domain.Transaction;
import az.millikart.pbl.domain.TransactionStatus;
import az.millikart.pbl.domain.UsageType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

// Сутки в SQL не считать: created_at без пояса, и H2 с PostgreSQL дали бы разное. Это делает DashboardService.
@org.springframework.stereotype.Repository
public interface DashboardRepository extends Repository<Transaction, UUID> {

    // CASE с суммами не писать: целое число в нём отбрасывает копейки. Список :terminalIds нужно передать и при
    // :unscoped.
    @Query("""
            SELECT MIN(t.createdAt),
                   pl.currency,
                   t.status,
                   COUNT(t),
                   SUM(COALESCE(t.capturedAmount, t.amount))
            FROM Transaction t JOIN t.link pl
            WHERE t.createdAt >= :from AND t.createdAt < :to
              AND (:unscoped = TRUE OR pl.terminalId IN :terminalIds)
            GROUP BY CAST(t.createdAt AS LocalDate), EXTRACT(HOUR FROM t.createdAt),
                     pl.currency, t.status
            """)
    List<Object[]> aggregateByHourBucket(@Param("from") Instant from,
                                         @Param("to") Instant to,
                                         @Param("unscoped") boolean unscoped,
                                         @Param("terminalIds") Collection<Integer> terminalIds);

    // [терминал, валюта, статус, число, сумма]
    @Query("""
            SELECT pl.terminalId,
                   pl.currency,
                   t.status,
                   COUNT(t),
                   SUM(COALESCE(t.capturedAmount, t.amount))
            FROM Transaction t JOIN t.link pl
            WHERE t.createdAt >= :from AND t.createdAt < :to
              AND (:unscoped = TRUE OR pl.terminalId IN :terminalIds)
            GROUP BY pl.terminalId, pl.currency, t.status
            """)
    List<Object[]> aggregateByTerminal(@Param("from") Instant from,
                                       @Param("to") Instant to,
                                       @Param("unscoped") boolean unscoped,
                                       @Param("terminalIds") Collection<Integer> terminalIds);

    // [начало часа, валюта, сумма]: по времени возврата, а не оплаты.
    @Query("""
            SELECT MIN(r.refundedAt),
                   pl.currency,
                   SUM(r.amount)
            FROM TransactionRefund r JOIN r.transaction t JOIN t.link pl
            WHERE r.refundedAt >= :from AND r.refundedAt < :to
              AND (:unscoped = TRUE OR pl.terminalId IN :terminalIds)
            GROUP BY CAST(r.refundedAt AS LocalDate), EXTRACT(HOUR FROM r.refundedAt), pl.currency
            """)
    List<Object[]> refundsByHourBucket(@Param("from") Instant from,
                                       @Param("to") Instant to,
                                       @Param("unscoped") boolean unscoped,
                                       @Param("terminalIds") Collection<Integer> terminalIds);

    // [терминал, валюта, сумма возвратов]
    @Query("""
            SELECT pl.terminalId,
                   pl.currency,
                   SUM(r.amount)
            FROM TransactionRefund r JOIN r.transaction t JOIN t.link pl
            WHERE r.refundedAt >= :from AND r.refundedAt < :to
              AND (:unscoped = TRUE OR pl.terminalId IN :terminalIds)
            GROUP BY pl.terminalId, pl.currency
            """)
    List<Object[]> refundsByTerminal(@Param("from") Instant from,
                                     @Param("to") Instant to,
                                     @Param("unscoped") boolean unscoped,
                                     @Param("terminalIds") Collection<Integer> terminalIds);

    // [создано, открыто, начата оплата, оплачено] по ссылкам периода. Взятые деньги — тоже «начата»: у старых строк
    // может не быть отметки карты.
    @Query("""
            SELECT COUNT(pl),
                   SUM(CASE WHEN EXISTS (SELECT 1 FROM Transaction opened WHERE opened.link = pl)
                            THEN 1 ELSE 0 END),
                   SUM(CASE WHEN EXISTS (SELECT 1 FROM Transaction started WHERE started.link = pl
                                         AND (started.cardSubmitted = TRUE OR started.status IN :paidStatuses))
                            THEN 1 ELSE 0 END),
                   SUM(CASE WHEN EXISTS (SELECT 1 FROM Transaction paid WHERE paid.link = pl
                                         AND paid.status IN :paidStatuses)
                            THEN 1 ELSE 0 END)
            FROM PaymentLink pl
            WHERE pl.createdAt >= :from AND pl.createdAt < :to
              AND (:unscoped = TRUE OR pl.terminalId IN :terminalIds)
            """)
    List<Object[]> linkFunnel(@Param("from") Instant from,
                              @Param("to") Instant to,
                              @Param("unscoped") boolean unscoped,
                              @Param("terminalIds") Collection<Integer> terminalIds,
                              @Param("paidStatuses") Collection<TransactionStatus> paidStatuses);

    // [создание ссылки, начало оплаченной попытки]: время самой оплаты не хранится.
    @Query("""
            SELECT pl.createdAt, MIN(t.createdAt)
            FROM Transaction t JOIN t.link pl
            WHERE pl.usageType = :usageType
              AND t.status IN :paidStatuses
              AND pl.createdAt >= :from AND pl.createdAt < :to
              AND (:unscoped = TRUE OR pl.terminalId IN :terminalIds)
            GROUP BY pl.id, pl.createdAt
            """)
    List<Object[]> paidLinkTimes(@Param("from") Instant from,
                                 @Param("to") Instant to,
                                 @Param("unscoped") boolean unscoped,
                                 @Param("terminalIds") Collection<Integer> terminalIds,
                                 @Param("usageType") UsageType usageType,
                                 @Param("paidStatuses") Collection<TransactionStatus> paidStatuses);

    // [статус ссылки, тип платежа, тип использования, число ссылок]
    @Query("""
            SELECT pl.status, pl.paymentType, pl.usageType, COUNT(pl)
            FROM PaymentLink pl
            WHERE pl.createdAt >= :from AND pl.createdAt < :to
              AND (:unscoped = TRUE OR pl.terminalId IN :terminalIds)
            GROUP BY pl.status, pl.paymentType, pl.usageType
            """)
    List<Object[]> aggregateLinks(@Param("from") Instant from,
                                  @Param("to") Instant to,
                                  @Param("unscoped") boolean unscoped,
                                  @Param("terminalIds") Collection<Integer> terminalIds);
}
