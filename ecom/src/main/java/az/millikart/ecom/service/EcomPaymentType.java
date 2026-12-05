package az.millikart.ecom.service;

import java.util.List;
import java.util.stream.Stream;

// Тип — по операциям заказа: колонки с типом в SQL провайдера нет. Отклонённые и отменённые операции тоже считаются.
public enum EcomPaymentType {
    SMS,
    DMS;

    public List<EcomOperationKind.TypePhase> signs() {
        return this == SMS
                ? EcomOperationKind.PURCHASE_SIGNS
                : Stream.concat(EcomOperationKind.AUTHORIZATION_SIGNS.stream(),
                        EcomOperationKind.CAPTURE_SIGNS.stream()).toList();
    }
}
