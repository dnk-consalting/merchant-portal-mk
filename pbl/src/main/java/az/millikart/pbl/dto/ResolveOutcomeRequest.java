package az.millikart.pbl.dto;

import jakarta.validation.constraints.NotNull;

// true — операция прошла, записать как подтверждённую; false — не прошла, снять запрет на повтор.
public record ResolveOutcomeRequest(@NotNull(message = "executed is required") Boolean executed) {
}
