package az.millikart.common.security;

import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

// Права проверять только этими константами, не строками. Роль из токена или базы разбирать через fromValue.
public enum Role {
    SYSTEM_ADMIN,
    COMPANY_HEAD,
    COMPANY_MANAGER,
    COMPANY_EMPLOYEE,
    AUDITOR,
    // Не пользователь, а программа мерчанта. Действует только на адресах внешнего API, см. ExternalApi.
    API_CLIENT;

    // Сравнивать точно, без trim и с учётом регистра: "system_admin" не должен стать администратором.
    private static final Map<String, Role> BY_NAME = Stream.of(values())
            .collect(Collectors.toUnmodifiableMap(Enum::name, Function.identity()));

    // Пусто — роль незнакома, нужно отказать. Role.valueOf не использовать: вместо 403 будет 500.
    public static Optional<Role> fromValue(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(BY_NAME.get(raw));
    }
}
