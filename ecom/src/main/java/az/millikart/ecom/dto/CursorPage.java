package az.millikart.ecom.dto;

import java.util.List;

// Курсор — номер последнего заказа, на последней странице пуст. OFFSET не использовать: он дорог для базы шлюза и
// пропускает или повторяет строки.
public record CursorPage<T>(
        List<T> content,
        String nextCursor
) {
}
