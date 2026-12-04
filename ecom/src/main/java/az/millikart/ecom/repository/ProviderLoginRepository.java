package az.millikart.ecom.repository;

import az.millikart.ecom.domain.ProviderLogin;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ProviderLoginRepository extends JpaRepository<ProviderLogin, Long> {

    // Только активные связи: отвязанный мерчант уходит из выписки вместе с историей. Заблокированный логин мерчантов
    // не теряет.
    @Query("select distinct p.merchantRid from ProviderLogin p where p.login in :logins "
            + "and p.linkStatus = 'Active' and p.merchantRid is not null order by p.merchantRid")
    List<String> findLinkedMerchantRids(@Param("logins") Collection<String> logins);

    List<ProviderLogin> findByMerchantRidIn(Collection<String> merchantRids);
}
