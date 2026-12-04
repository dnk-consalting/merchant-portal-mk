package az.millikart.common.money;

import az.millikart.common.security.Role;
import java.util.EnumSet;
import java.util.Set;

// Общие для pbl и ecom: деньги те же, права не должны разойтись.
public final class MoneyActionRoles {

    // COMPANY_EMPLOYEE не добавлять: возврат двигает деньги обратно.
    public static final Set<Role> REFUND = EnumSet.of(Role.SYSTEM_ADMIN, Role.COMPANY_HEAD, Role.COMPANY_MANAGER);

    public static final Set<Role> CAPTURE =
            EnumSet.of(Role.SYSTEM_ADMIN, Role.COMPANY_HEAD, Role.COMPANY_MANAGER, Role.COMPANY_EMPLOYEE);

    // Только администратор, после сверки с провайдером.
    public static final Set<Role> RESOLVE = EnumSet.of(Role.SYSTEM_ADMIN);

    private MoneyActionRoles() {
    }
}
