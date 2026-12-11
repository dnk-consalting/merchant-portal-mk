package az.millikart.pbl.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Оплата во внешнем API. От карты — только последние 4 цифры; адреса и браузера плательщика, данных клиента и
// действий портала здесь нет и быть не должно.
public record ExternalPaymentResponse(
        UUID id,
        UUID paymentLinkId,
        String status,
        BigDecimal amount,
        BigDecimal capturedAmount,
        BigDecimal refundedAmount,
        String currency,
        String cardLast4,
        String rrn,
        String approvalCode,
        String providerOrderId,
        String failureReason,
        Instant createdAt
) {

    private static final Pattern LAST_FOUR_DIGITS = Pattern.compile("(\\d{4})$");

    public static ExternalPaymentResponse of(TransactionResponse payment) {
        return new ExternalPaymentResponse(
                payment.id(),
                payment.paymentLinkId(),
                payment.status(),
                payment.amount(),
                payment.capturedAmount(),
                payment.refundedAmount() != null ? payment.refundedAmount() : BigDecimal.ZERO,
                payment.currency(),
                lastFour(payment.cardNumberMasked()),
                payment.rrn(),
                payment.approvalCode(),
                payment.providerOrderId(),
                payment.failureReason(),
                payment.createdAt());
    }

    // Маска не той формы — null: первые шесть цифр наружу не уходят ни в каком виде.
    static String lastFour(String maskedCard) {
        if (maskedCard == null) {
            return null;
        }
        Matcher matcher = LAST_FOUR_DIGITS.matcher(maskedCard);
        return matcher.find() ? matcher.group(1) : null;
    }
}
