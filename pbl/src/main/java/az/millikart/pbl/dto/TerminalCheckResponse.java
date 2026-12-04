package az.millikart.pbl.dto;

import az.millikart.txpg.dto.TerminalCheckResult;

// message — текст провайдера, если он есть.
public record TerminalCheckResponse(
        TerminalCheckResult.Outcome outcome,
        String providerErrorCode,
        String message
) {

    public static TerminalCheckResponse of(TerminalCheckResult result) {
        return new TerminalCheckResponse(result.outcome(), result.providerErrorCode(), result.providerMessage());
    }
}
