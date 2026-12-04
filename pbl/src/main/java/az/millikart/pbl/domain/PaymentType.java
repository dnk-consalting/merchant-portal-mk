package az.millikart.pbl.domain;

public enum PaymentType {
    // Авторизация и списание одним шагом.
    SMS,
    // Сначала холд, списание позже.
    DMS
}
