package az.millikart.pbl.dto;

import java.math.BigDecimal;

// Данные клиента сюда не класть: адрес пересылают, а страницу читают боты мессенджеров.
public record PaymentPageView(String merchantName, BigDecimal amount, String currency, String description) {
}
