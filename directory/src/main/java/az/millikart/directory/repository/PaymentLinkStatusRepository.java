package az.millikart.directory.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Repository;

// Таблица принадлежит pbl, сущность для неё не заводить. Каждый UPDATE поднимает version: иначе pbl сохранит старую
// копию и вернёт прежний статус.
@Repository
public class PaymentLinkStatusRepository {

    private static final Logger log = LoggerFactory.getLogger(PaymentLinkStatusRepository.class);

    // Строки, а не enum: enum из pbl здесь недоступен.
    private static final String ACTIVE = "ACTIVE";
    private static final String SUSPENDED = "SUSPENDED";
    private static final String EXPIRED = "EXPIRED";

    private static final String TABLE = "payment_links";

    // COALESCE нужен: у строк, вставленных мимо Hibernate, version — NULL, а NULL + 1 остался бы NULL.
    private static final String BUMP_VERSION = "version = COALESCE(version, 0) + 1 ";

    @PersistenceContext
    private EntityManager entityManager;

    private final SharedTables sharedTables;

    public PaymentLinkStatusRepository(SharedTables sharedTables) {
        this.sharedTables = sharedTables;
    }

    // Только ACTIVE: иначе после разблокировки не узнать, какой статус был у ссылки.
    public int suspendActiveLinks(Integer terminalId) {
        if (linksTableMissing()) {
            return 0;
        }
        return entityManager.createNativeQuery(
                        "UPDATE payment_links SET status = :suspended, " + BUMP_VERSION
                                + "WHERE terminal_id = :terminalId AND status = :active")
                .setParameter("suspended", SUSPENDED)
                .setParameter("terminalId", terminalId)
                .setParameter("active", ACTIVE)
                .executeUpdate();
    }

    // Пустой expires_at — ссылка без срока, она считается живой.
    public int resumeSuspendedLinks(Integer terminalId, Instant now) {
        if (linksTableMissing()) {
            return 0;
        }
        return entityManager.createNativeQuery(
                        "UPDATE payment_links SET status = :active, " + BUMP_VERSION
                                + "WHERE terminal_id = :terminalId AND status = :suspended "
                                + "AND (expires_at IS NULL OR expires_at > :now)")
                .setParameter("active", ACTIVE)
                .setParameter("terminalId", terminalId)
                .setParameter("suspended", SUSPENDED)
                .setParameter("now", now)
                .executeUpdate();
    }

    // Истёкшие не возвращать в ACTIVE: такая ссылка отказывала бы каждому плательщику.
    public int expireSuspendedLinks(Integer terminalId, Instant now) {
        if (linksTableMissing()) {
            return 0;
        }
        return entityManager.createNativeQuery(
                        "UPDATE payment_links SET status = :expired, " + BUMP_VERSION
                                + "WHERE terminal_id = :terminalId AND status = :suspended "
                                + "AND expires_at IS NOT NULL AND expires_at <= :now")
                .setParameter("expired", EXPIRED)
                .setParameter("terminalId", terminalId)
                .setParameter("suspended", SUSPENDED)
                .setParameter("now", now)
                .executeUpdate();
    }

    // Если pbl ещё не запускали, таблицы нет, но блокировка должна пройти. Ответ не кэшировать: таблица появится с
    // выкатом pbl.
    private boolean linksTableMissing() {
        if (!sharedTables.missing(TABLE)) {
            return false;
        }
        log.warn("Table {} is absent from this database: no payment links to move. "
                + "Expected only where pbl has never migrated against it.", TABLE);
        return true;
    }
}
