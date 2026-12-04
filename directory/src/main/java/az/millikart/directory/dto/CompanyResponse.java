package az.millikart.directory.dto;

import java.time.Instant;

public record CompanyResponse(
        String id,
        String name,
        String status,
        // Только для SYSTEM_ADMIN, остальным null. Пароля в ответе нет вовсе.
        String providerLogin,
        // VÖEN — открытый реквизит, печатается на чеке. null, если не задан.
        String taxId,
        String createdBy,
        Instant createdAt,
        String updatedBy,
        Instant updatedAt
) {
}
