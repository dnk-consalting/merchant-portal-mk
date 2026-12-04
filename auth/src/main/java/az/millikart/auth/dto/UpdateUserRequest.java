package az.millikart.auth.dto;

import az.millikart.common.validation.ValidPassword;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

public record UpdateUserRequest(
        @Size(max = 255, message = "Full name must be at most 255 characters")
        String fullName,
        String role,
        @ValidPassword
        String password,
        String status,
        // null — не менять, пустая строка — убрать компанию (только ролям вне компании). Меняет только SYSTEM_ADMIN.
        String companyId,
        // null — не менять, список заменяет прежний. Сотруднику нужен хотя бы один терминал его компании.
        @Size(max = 500, message = "At most 500 terminals can be assigned")
        List<@NotNull(message = "Terminal ID must not be null") Integer> terminalIds,
        // null — не менять. Запретить можно только ролям компании; руководитель себе не меняет.
        Boolean dmsLinksAllowed
) {
}
