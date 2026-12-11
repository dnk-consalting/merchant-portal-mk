package az.millikart.common.exception;

public class InvalidStateException extends RuntimeException {

    private final String code;

    public InvalidStateException(String message) {
        this(null, message);
    }

    // code — для программы-клиента: по нему она отличает отказы с одним статусом.
    public InvalidStateException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
