package id.analisakoe.fin.repository;

import id.analisakoe.fin.entity.AccountDetermination;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface AccountDeterminationRepository extends JpaRepository<AccountDetermination, Long> {

    Optional<AccountDetermination> findByTenantIdAndCompanyIdAndTrxKeyAndAccountRoleAndIsActiveTrue(
        Long tenantId, Long companyId, String trxKey, String accountRole);

    List<AccountDetermination> findByTenantIdAndCompanyIdAndTrxKeyAndIsActiveTrue(
        Long tenantId, Long companyId, String trxKey);

    List<AccountDetermination> findByTenantIdAndCompanyIdAndModuleAndIsActiveTrueOrderById(
        Long tenantId, Long companyId, String module);
}
