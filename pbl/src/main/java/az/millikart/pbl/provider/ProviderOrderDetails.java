package az.millikart.pbl.provider;

import az.millikart.txpg.ProviderPayloads;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// Ничего не бросает: карточка операции не должна падать из-за чужого формата.
public final class ProviderOrderDetails {

    private static final Logger log = LoggerFactory.getLogger(ProviderOrderDetails.class);

    // Любое поле бывает null.
    public record TransactionFacts(String maskedCard, String rrn, String approvalCode) {

        static final TransactionFacts EMPTY = new TransactionFacts(null, null, null);
    }

    // Любое поле бывает null. Время — строкой, как прислал провайдер.
    public record ReceiptFacts(String cardBrand, String cardLastFour, String rrn, String approvalCode,
                               String operationTime) {
    }

    // Void искать по вхождению: бывает «Purchase - Void».
    static final String DESCRIPTION_PURCHASE = "Purchase";

    static final String DESCRIPTION_REFUND = "Refund";

    static final String DESCRIPTION_VOID_MARKER = "Void";

    private ProviderOrderDetails() {
    }

    // orderPayload бывает null, результат — никогда.
    public static TransactionFacts read(Map<String, Object> orderPayload) {
        if (orderPayload == null) {
            return TransactionFacts.EMPTY;
        }
        String maskedCard = maskedCard(orderPayload);

        Map<String, Object> record = purchaseRecord(orderPayload);
        if (record == null) {
            // Копии для лога — только на DEBUG: вызов идёт на каждую строку списка.
            if (log.isDebugEnabled()) {
                log.debug("Order payload carries no usable card operation record (order id {}): trans={}, lastTran={}",
                        orderPayload.get("id"), forLog(orderPayload.get("trans")), forLog(orderPayload.get("lastTran")));
            }
            return new TransactionFacts(maskedCard, null, null);
        }
        return new TransactionFacts(
                maskedCard,
                ProviderPayloads.scalarText(record.get("rrn")),
                ProviderPayloads.scalarText(record.get("approvalCode")));
    }

    // Только последние 4 цифры карты: чек открывается без входа, а первые шесть выдают банк.
    public static ReceiptFacts receiptFacts(Map<String, Object> orderPayload) {
        if (orderPayload == null) {
            return new ReceiptFacts(null, null, null, null, null);
        }
        TransactionFacts facts = read(orderPayload);
        Map<String, Object> srcToken = asMap(orderPayload.get("srcToken"));
        Map<String, Object> card = srcToken != null ? asMap(srcToken.get("card")) : null;
        String brand = card != null ? ProviderPayloads.scalarText(card.get("brand")) : null;
        Map<String, Object> record = purchaseRecord(orderPayload);
        String operationTime = record != null ? ProviderPayloads.scalarText(record.get("regTime")) : null;
        return new ReceiptFacts(brand, lastFour(facts.maskedCard()), facts.rrn(), facts.approvalCode(), operationTime);
    }

    // Незнакомая маска — пусто: на чек должны попасть только цифры.
    private static String lastFour(String maskedCard) {
        if (maskedCard == null || maskedCard.length() < 4) {
            return null;
        }
        String tail = maskedCard.substring(maskedCard.length() - 4);
        return tail.chars().allMatch(c -> c >= '0' && c <= '9') ? tail : null;
    }

    // Есть запись операции — плательщик отправил карту. То же правило в миграции pbl/016.
    public static boolean hasCardOperation(Map<String, Object> orderPayload) {
        return orderPayload != null
                && orderPayload.get("trans") instanceof List<?> trans
                && !trans.isEmpty();
    }

    // Банк снял холд без списания. Нет списка операций или сумма не читается — считаем недоказанным.
    public static boolean isReleasedAuthorization(Map<String, Object> orderPayload) {
        if (orderPayload == null
                || !"Closed".equals(ProviderPayloads.scalarText(orderPayload.get("status")))
                || !"Authorized".equals(ProviderPayloads.scalarText(orderPayload.get("prevStatus")))
                || !(orderPayload.get("trans") instanceof List<?> trans)
                || trans.isEmpty()) {
            return false;
        }
        for (Object element : trans) {
            Map<String, Object> record = asMap(element);
            BigDecimal cleared = record != null ? decimal(record.get("clearAmount")) : null;
            if (cleared == null || cleared.signum() > 0) {
                return false;
            }
        }
        return true;
    }

    // Сколько списано по заказу. Пусто — не знаем: сумма не читается, был реверсал или возврат либо не сошёлся итог
    // заказа.
    public static Optional<BigDecimal> capturedAmount(Map<String, Object> orderPayload) {
        if (orderPayload == null || !(orderPayload.get("trans") instanceof List<?> trans)) {
            return Optional.empty();
        }
        BigDecimal captured = BigDecimal.ZERO;
        for (Object element : trans) {
            Map<String, Object> record = asMap(element);
            if (record == null) {
                return Optional.empty();
            }
            if (!"Normal".equals(ProviderPayloads.scalarText(record.get("billingStatus")))
                    || ProviderPayloads.scalarText(record.get("ridByPmo")) == null) {
                // Неуспешная операция денег не двигала.
                continue;
            }
            BigDecimal cleared = decimal(record.get("clearAmount"));
            if (cleared == null || cleared.signum() < 0 || isTrue(record.get("isReversal"))) {
                return Optional.empty();
            }
            captured = captured.add(cleared);
        }
        if (captured.signum() <= 0 || captured.stripTrailingZeros().scale() > 2) {
            return Optional.empty();
        }
        Object total = orderPayload.get("clearedChargeAmount");
        if (total != null) {
            BigDecimal cleared = decimal(total);
            if (cleared == null || cleared.compareTo(captured) != 0) {
                return Optional.empty();
            }
        }
        return Optional.of(captured.setScale(2, RoundingMode.UNNECESSARY));
    }

    private static BigDecimal decimal(Object value) {
        String text = ProviderPayloads.scalarText(value);
        if (text == null) {
            return null;
        }
        try {
            return new BigDecimal(text.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // Маска как есть: последние четыре цифры отрежет фронтенд.
    private static String maskedCard(Map<String, Object> orderPayload) {
        Map<String, Object> srcToken = asMap(orderPayload.get("srcToken"));
        return srcToken != null ? ProviderPayloads.scalarText(srcToken.get("displayName")) : null;
    }

    // Нужны RRN и код авторизации именно покупки, а не возврата.
    private static Map<String, Object> purchaseRecord(Map<String, Object> orderPayload) {
        List<Map<String, Object>> candidates = new ArrayList<>();
        if (orderPayload.get("trans") instanceof List<?> trans) {
            for (Object element : trans) {
                Map<String, Object> record = asMap(element);
                if (record != null && isPurchaseCandidate(record)) {
                    candidates.add(record);
                }
            }
        }
        Map<String, Object> chosen = earliest(preferPurchase(candidates));
        if (chosen != null) {
            return chosen;
        }
        // lastTran бывает вместо списка. Фильтры те же: последняя операция может быть возвратом.
        Map<String, Object> lastTran = asMap(orderPayload.get("lastTran"));
        return lastTran != null && isPurchaseCandidate(lastTran) ? lastTran : null;
    }

    private static boolean isPurchaseCandidate(Map<String, Object> record) {
        if (isTrue(record.get("isReversal"))) {
            return false;
        }
        String description = ProviderPayloads.scalarText(record.get("description"));
        if (description == null) {
            // Без описания бывают DMS-операции, не отбрасывать.
            return true;
        }
        return !DESCRIPTION_REFUND.equals(description) && !description.contains(DESCRIPTION_VOID_MARKER);
    }

    // Purchase — предпочтение, а не фильтр: у DMS описание неизвестно, и такие платежи остались бы без RRN.
    private static List<Map<String, Object>> preferPurchase(List<Map<String, Object>> candidates) {
        List<Map<String, Object>> purchases = new ArrayList<>();
        for (Map<String, Object> record : candidates) {
            if (DESCRIPTION_PURCHASE.equals(ProviderPayloads.scalarText(record.get("description")))) {
                purchases.add(record);
            }
        }
        return purchases.isEmpty() ? candidates : purchases;
    }

    // regTime сравнивать строкой, не парсить: неожиданный формат уронил бы карточку операции.
    private static Map<String, Object> earliest(List<Map<String, Object>> records) {
        Map<String, Object> best = null;
        String bestTime = null;
        for (Map<String, Object> record : records) {
            String time = ProviderPayloads.scalarText(record.get("regTime"));
            if (best == null) {
                best = record;
                bestTime = time;
                continue;
            }
            if (time != null && (bestTime == null || time.compareTo(bestTime) < 0)) {
                best = record;
                bestTime = time;
            }
        }
        return best;
    }

    // Строка "true" — тоже реверсал.
    private static boolean isTrue(Object value) {
        return Boolean.TRUE.equals(value) || (value instanceof String s && s.trim().equalsIgnoreCase("true"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    }

    // В лог — только через withoutSecrets.
    private static Object forLog(Object value) {
        if (value instanceof Map<?, ?>) {
            return ProviderPayloads.withoutSecrets(asMap(value));
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>(list.size());
            for (Object element : list) {
                copy.add(forLog(element));
            }
            return copy;
        }
        return value;
    }
}
