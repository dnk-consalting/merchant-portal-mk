package az.millikart.pbl.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "terminals")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Terminal {

    @Id
    @Column(name = "id", nullable = false)
    private Integer id;

    @Column(name = "name", nullable = false)
    private String name;

    // К провайдеру ходим с логином компании, а не с этим.
    @Column(name = "login", nullable = false)
    private String login;

    @Column(name = "company_id", nullable = true)
    private String companyId;

    // Номер терминала у провайдера. Без него платежи не принимаются.
    @Column(name = "terminal_rid")
    private String terminalRid;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    @Builder.Default
    private TerminalStatus status = TerminalStatus.ACTIVE;

    // Запрет DMS касается только новых ссылок.
    @Column(name = "dms_allowed", nullable = false)
    @Builder.Default
    private boolean dmsAllowed = true;

    public boolean isBlocked() {
        return status == TerminalStatus.BLOCKED;
    }
}
