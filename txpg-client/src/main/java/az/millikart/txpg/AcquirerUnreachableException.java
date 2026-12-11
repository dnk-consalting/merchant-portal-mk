package az.millikart.txpg;

import az.millikart.common.exception.BusinessException;

// Эквайер не ответил на опрос статуса или упал: заказ не тронут, можно спросить позже. Для breaker и retry это сбой,
// в отличие от отказа шлюза.
public class AcquirerUnreachableException extends BusinessException {

    public AcquirerUnreachableException(String message) {
        super(message);
    }
}
