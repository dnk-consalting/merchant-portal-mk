package az.millikart.directory;

import static org.assertj.core.api.Assertions.assertThat;

import az.millikart.directory.repository.AuditLogQueryRepository;
import java.lang.reflect.Method;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;

// Репозиторий чтения журнала не должен уметь удалять.
class AuditLogQueryRepositoryReadOnlyTest {

    @Test
    void theOnlyMethodReadsAPage() throws NoSuchMethodException {
        assertThat(Arrays.stream(AuditLogQueryRepository.class.getMethods()).map(Method::getName))
                .containsExactly("findAll");
        assertThat(AuditLogQueryRepository.class.getMethod("findAll", Specification.class, Pageable.class)).isNotNull();
    }
}
