package az.millikart.auth.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

// Клиент внешнего API — программа мерчанта, а не пользователь. В базе только хэш секрета.
@Entity
@Table(name = "api_clients")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ApiClient {

    public static final String STATUS_ACTIVE = "ACTIVE";
    // Обратно в ACTIVE не возвращается: вместо отозванного клиента выпускают нового.
    public static final String STATUS_REVOKED = "REVOKED";

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    // Не секрет: исполнитель в журнале и sub токена. Не меняется и после отзыва не выдаётся заново.
    @Column(name = "client_id", nullable = false, unique = true, length = 32, updatable = false)
    private String clientId;

    @Column(name = "secret_hash", nullable = false, length = 64)
    private String secretHash;

    @Column(name = "name", nullable = false)
    private String name;

    // Не меняется: ссылки клиента заведены на терминалах этой компании.
    @Column(name = "company_id", nullable = false, updatable = false)
    private String companyId;

    @Column(name = "dms_links_allowed", nullable = false)
    private boolean dmsLinksAllowed;

    @Column(name = "status", nullable = false, length = 20)
    private String status;

    @Column(name = "created_by", updatable = false)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "secret_changed_at", nullable = false)
    private Instant secretChangedAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    public boolean isActive() {
        return STATUS_ACTIVE.equals(status);
    }
}
