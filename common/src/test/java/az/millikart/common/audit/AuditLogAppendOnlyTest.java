package az.millikart.common.audit;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.hibernate.annotations.Immutable;

// Журнал нельзя править и удалять из приложения. Наследование JpaRepository вернуло бы deleteAll.
@DisplayName("the audit journal cannot be edited or deleted from the application")
class AuditLogAppendOnlyTest {

    // Ровно один метод: любое наследование добавит удаление.
    @Test
    void repositoryExposesNothingButSave() {
        List<String> methods = Arrays.stream(AuditLogRepository.class.getMethods())
                .map(Method::getName)
                .toList();

        assertThat(methods)
                .as("the write side needs exactly one method, and it adds a row")
                .containsExactly("save");
    }

    // У записи не должно быть сеттеров, иначе её можно изменить и сохранить.
    @Test
    void entityHasNoSetters() {
        List<String> setters = Arrays.stream(AuditLog.class.getMethods())
                .map(Method::getName)
                .filter(name -> name.startsWith("set"))
                .toList();

        assertThat(setters).isEmpty();
    }

    // save с существующим id переписал бы запись, поэтому id и время снаружи не задаются.
    @Test
    void builderCannotChooseTheIdOrTheTime() {
        List<String> builderMethods = Arrays.stream(AuditLog.AuditLogBuilder.class.getMethods())
                .map(Method::getName)
                .toList();

        assertThat(builderMethods).doesNotContain("id", "createdAt");
    }

    @Test
    void entityIsImmutableForHibernate() {
        assertThat(AuditLog.class.isAnnotationPresent(Immutable.class)).isTrue();
    }
}
