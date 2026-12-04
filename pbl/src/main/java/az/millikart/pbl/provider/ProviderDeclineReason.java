package az.millikart.pbl.provider;

import java.util.List;
import java.util.Map;
import java.util.Optional;

// Описание отказа важнее кода. Неожиданный формат — пусто, а не исключение.
public final class ProviderDeclineReason {

    // Отказ модуля e-commerce.
    static final String DECLINE_DESCRIPTION = "DeclineDescription";

    // Описание и код отказа процессинга.
    static final String PMO_DECLINE_DESCRIPTION = "PmoDeclineDescription";

    static final String PMO_RESULT_CODE = "PmoResultCode";

    // Бывает и у успешного заказа: причиной отказа не считать.
    static final String PMO_RESULT_CODE_APPROVED = "Approved";

    private ProviderDeclineReason() {
    }

    public static Optional<String> extract(Map<String, Object> orderDetails) {
        if (orderDetails == null) {
            return Optional.empty();
        }
        Object custAttrs = orderDetails.get("custAttrs");
        if (!(custAttrs instanceof List<?> attrs)) {
            return Optional.empty();
        }
        Optional<String> declineDescription = valueOf(attrs, DECLINE_DESCRIPTION);
        if (declineDescription.isPresent()) {
            return declineDescription;
        }
        Optional<String> pmoDeclineDescription = valueOf(attrs, PMO_DECLINE_DESCRIPTION);
        if (pmoDeclineDescription.isPresent()) {
            return pmoDeclineDescription;
        }
        return valueOf(attrs, PMO_RESULT_CODE)
                .filter(code -> !PMO_RESULT_CODE_APPROVED.equals(code));
    }

    private static Optional<String> valueOf(List<?> attrs, String rid) {
        for (Object element : attrs) {
            if (!(element instanceof Map<?, ?> attr)) {
                continue;
            }
            if (!rid.equals(attr.get("rid"))) {
                continue;
            }
            Object value = attr.get("valAsStr");
            if (value == null) {
                continue;
            }
            String text = String.valueOf(value);
            if (!text.isBlank()) {
                return Optional.of(text);
            }
        }
        return Optional.empty();
    }
}
