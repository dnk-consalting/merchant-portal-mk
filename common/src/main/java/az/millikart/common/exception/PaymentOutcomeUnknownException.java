package az.millikart.common.exception;

// Деньги могли уйти: статус не менять, вслепую не повторять. Не наследовать от BusinessException: 400 читается как
// «повтори», а это двойной возврат.
public class PaymentOutcomeUnknownException extends RuntimeException {

    public PaymentOutcomeUnknownException(String message) {
        super(message);
    }

    public PaymentOutcomeUnknownException(String message, Throwable cause) {
        super(message, cause);
    }
}
