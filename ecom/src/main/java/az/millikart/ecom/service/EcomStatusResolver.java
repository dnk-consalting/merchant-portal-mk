package az.millikart.ecom.service;

import java.math.BigDecimal;

// Статус берём у провайдера. По деньгам — только у DMS со списаниями и когда статус провайдера ничего не говорит.
public final class EcomStatusResolver {

    // PARTIALLY_PAID — списано меньше суммы заказа. CANCELED — одобрено, но ничего не списано.
    public enum EcomStatus {
        PENDING,
        AUTHORIZED,
        SUCCESS,
        PARTIALLY_PAID,
        FAILED,
        PARTIALLY_REFUNDED,
        REFUNDED,
        CANCELED
    }

    private static final String AUTHORIZED_ORDER = "Authorized";
    private static final String CLOSED_ORDER = "Closed";

    private EcomStatusResolver() {
    }

    // FullyPaid — всегда успех, сумму не сверять. SMS — по статусу провайдера. DMS со списаниями — по деньгам: он
    // может остаться Authorized.
    public static EcomStatus resolve(EcomStatus byProvider, EcomStatus byMoney, boolean dms, boolean moneyMoved) {
        if (byProvider == null) {
            return byMoney;
        }
        if (byProvider == EcomStatus.SUCCESS) {
            return byProvider;
        }
        return dms && moneyMoved ? byMoney : byProvider;
    }

    // Сверка точная, незнакомое слово — null, а не отказ. У Closed результат — в предыдущем статусе.
    public static EcomStatus byProviderStatus(String status, String prevStatus, boolean refundApproved) {
        if (CLOSED_ORDER.equals(status)) {
            // Провайдер сам снял холд, который не списали.
            if (AUTHORIZED_ORDER.equals(prevStatus)) {
                return EcomStatus.CANCELED;
            }
            return CLOSED_ORDER.equals(prevStatus) ? null : byProviderStatus(prevStatus, null, refundApproved);
        }
        if (status == null) {
            return null;
        }
        return switch (status) {
            case "FullyPaid" -> EcomStatus.SUCCESS;
            // PartPaid — это и частичный возврат, и неполная оплата. Различаем по наличию возврата, а не по суммам.
            case "PartPaid" -> refundApproved ? EcomStatus.PARTIALLY_REFUNDED : EcomStatus.PARTIALLY_PAID;
            case "Refused" -> EcomStatus.REFUNDED;
            case "Cancelled" -> EcomStatus.CANCELED;
            case "Rejected", "Declined", "Failed", "Expired" -> EcomStatus.FAILED;
            case AUTHORIZED_ORDER -> EcomStatus.AUTHORIZED;
            default -> null;
        };
    }

    // capturedAmount — уже без отменённого. onlyDeclined — ни одной одобренной операции; одобренная с незнакомым кодом
    // — не отказ.
    public static EcomStatus byMoney(BigDecimal capturedAmount,
                                     BigDecimal refundedAmount,
                                     BigDecimal orderAmount,
                                     boolean approvedPayment,
                                     boolean onlyDeclined,
                                     String providerStatus) {
        BigDecimal captured = capturedAmount != null ? capturedAmount : BigDecimal.ZERO;
        BigDecimal refunded = refundedAmount != null ? refundedAmount : BigDecimal.ZERO;

        if (captured.signum() > 0) {
            if (refunded.signum() > 0) {
                // Возврат сравниваем со списанным, а не с суммой заказа. Он важнее недоплаты.
                return refunded.compareTo(captured) >= 0 ? EcomStatus.REFUNDED : EcomStatus.PARTIALLY_REFUNDED;
            }
            // Списать могут и больше суммы заказа, это полная оплата.
            return orderAmount != null && captured.compareTo(orderAmount) < 0
                    ? EcomStatus.PARTIALLY_PAID
                    : EcomStatus.SUCCESS;
        }
        if (approvedPayment) {
            // Одобрено, но ничего не списано. Пока заказ Authorized, холд ещё могут списать, иначе это отмена.
            return AUTHORIZED_ORDER.equals(providerStatus) ? EcomStatus.AUTHORIZED : EcomStatus.CANCELED;
        }
        if (refunded.signum() > 0) {
            // Возврат есть, а списания и холда нет: показываем как возврат.
            return EcomStatus.REFUNDED;
        }
        return onlyDeclined ? EcomStatus.FAILED : EcomStatus.PENDING;
    }
}
