package az.millikart.ecom.dto;

import jakarta.validation.constraints.NotNull;

// Итог сверки с провайдером идёт только в журнал: деньги видны в выписке.
public record EcomResolveRequest(@NotNull(message = "executed is required") Boolean executed) {
}
