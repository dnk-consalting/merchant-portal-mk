package az.millikart.txpg;

import az.millikart.common.exception.BusinessException;

// Шлюз отказал, ничего не выполнено. Breaker и retry такой отказ не считают: иначе неверный пароль одной компании
// остановил бы платежи всем.
public class AcquirerDeclinedException extends BusinessException {

    public AcquirerDeclinedException(String message) {
        super(message);
    }
}
