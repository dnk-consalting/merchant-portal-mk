package az.millikart.auth.dto;

public record MfaBackupCodesStatus(boolean mfaEnabled, long remaining) {
}
