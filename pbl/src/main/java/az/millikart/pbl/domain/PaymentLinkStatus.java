package az.millikart.pbl.domain;

import com.fasterxml.jackson.annotation.JsonCreator;

public enum PaymentLinkStatus {
    ACTIVE,
    EXPIRED,
    COMPLETED,
    CANCELED,
    // Терминал заблокирован. Ставит и снимает только directory вместе с блокировкой, вручную не изменить.
    SUSPENDED;

    @JsonCreator
    public static PaymentLinkStatus fromValue(String value) {
        if (value == null) return null;
        if ("CANCELLED".equalsIgnoreCase(value)) {
            return CANCELED;
        }
        for (PaymentLinkStatus s : values()) {
            if (s.name().equalsIgnoreCase(value)) {
                return s;
            }
        }
        throw new IllegalArgumentException("Unknown status: " + value);
    }
}

