package az.millikart.ecom.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

// Связь логина провайдера с мерчантом из последней синхронизации. У логина без связей мерчант пуст.
@Entity
@Table(name = "provider_logins")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ProviderLogin {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false)
    private Long id;

    @Column(name = "login", nullable = false)
    private String login;

    @Column(name = "login_status")
    private String loginStatus;

    @Column(name = "link_status")
    private String linkStatus;

    @Column(name = "merchant_rid")
    private String merchantRid;

    @Column(name = "merchant_title")
    private String merchantTitle;

    @Column(name = "synced_at", nullable = false)
    private Instant syncedAt;
}
