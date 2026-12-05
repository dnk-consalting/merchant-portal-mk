package az.millikart.common.security;

import java.security.Principal;
import java.util.Collection;
import java.util.Collections;

import lombok.Getter;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

public class UserPrincipal implements UserDetails, Principal {

    @Getter
    private final String userId;
    private final String username;
    // Только для логов и сообщений, права по ней не решать.
    @Getter
    private final String rawRole;
    // null — роль незнакома, нужно отказать.
    @Getter
    private final Role role;
    @Getter
    private final String companyId;
    // Право создавать DMS-ссылки; у SYSTEM_ADMIN не проверяется.
    @Getter
    private final boolean dmsLinksAllowed;
    private final Collection<? extends GrantedAuthority> authorities;

    public UserPrincipal(String userId, String username, String role, String companyId) {
        this(userId, username, role, companyId, false);
    }

    public UserPrincipal(String userId, String username, String role, String companyId, boolean dmsLinksAllowed) {
        this.userId = userId;
        this.username = username;
        this.rawRole = role;
        this.role = Role.fromValue(role).orElse(null);
        this.companyId = companyId;
        this.dmsLinksAllowed = dmsLinksAllowed;
        if (role != null && !role.isBlank()) {
            String roleName = role.startsWith("ROLE_") ? role : "ROLE_" + role;
            this.authorities = Collections.singletonList(new SimpleGrantedAuthority(roleName));
        } else {
            this.authorities = Collections.emptyList();
        }
    }

    @Override
    public String getName() {
        return username != null ? username : userId;
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return authorities;
    }

    @Override
    public String getPassword() {
        return null;
    }

    @Override
    public String getUsername() {
        return username;
    }

    @Override
    public boolean isAccountNonExpired() {
        return true;
    }

    @Override
    public boolean isAccountNonLocked() {
        return true;
    }

    @Override
    public boolean isCredentialsNonExpired() {
        return true;
    }

    @Override
    public boolean isEnabled() {
        return true;
    }

    public static String getUserId(UserPrincipal principal) {
        return principal != null ? principal.getUserId() : null;
    }

    public static String getUsername(UserPrincipal principal) {
        return principal != null ? principal.getUsername() : "system";
    }

    // null — нет пользователя или роль незнакома: доступ закрыт.
    public static Role getRole(UserPrincipal principal) {
        return principal != null ? principal.getRole() : null;
    }

    public static String getRawRole(UserPrincipal principal) {
        return principal != null ? principal.getRawRole() : null;
    }

    public static String getCompanyId(UserPrincipal principal) {
        return principal != null ? principal.getCompanyId() : null;
    }

    public static boolean isDmsLinksAllowed(UserPrincipal principal) {
        return principal != null && principal.isDmsLinksAllowed();
    }
}
