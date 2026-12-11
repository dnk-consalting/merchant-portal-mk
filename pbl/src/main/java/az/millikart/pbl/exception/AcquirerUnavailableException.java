package az.millikart.pbl.exception;

// Эквайер не дал ответа на опрос статуса: платёж не тронут, можно спросить позже. Для внешнего API — 503 с кодом,
// а не 400: программа прочла бы 400 как свою ошибку и не повторила запрос.
public class AcquirerUnavailableException extends RuntimeException {

    private final String code;

    public AcquirerUnavailableException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
