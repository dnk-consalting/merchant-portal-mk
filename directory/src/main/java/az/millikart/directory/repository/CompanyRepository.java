package az.millikart.directory.repository;

import az.millikart.directory.domain.Company;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface CompanyRepository extends JpaRepository<Company, String> {

    // Фильтр — в запросе, иначе страницы будут короткими. Без escape '!' введённый % вернёт всю таблицу. Без cast
    // пустой поиск даст 500 на PostgreSQL.
    @Query("""
            select c from Company c
            where c.status <> :excluded
              and (:search is null
                   or lower(c.name) like lower(cast(:search as string)) escape '!'
                   or lower(c.id) like lower(cast(:search as string)) escape '!')
            """)
    Page<Company> search(@Param("excluded") String excluded,
                         @Param("search") String search,
                         Pageable pageable);

    // Удалённые тоже считаются: их логин остаётся занятым.
    boolean existsByProviderLogin(String providerLogin);

    boolean existsByProviderLoginAndIdNot(String providerLogin, String id);

    // Удалённые тоже: их логин остаётся занятым.
    @Query("select c.providerLogin from Company c where c.providerLogin is not null")
    List<String> findAllProviderLogins();
}
