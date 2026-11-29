package id.analisakoe.fin.repository;
import id.analisakoe.fin.entity.CashBankTrx;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
public interface CashBankTrxRepository extends JpaRepository<CashBankTrx, Long> {
    List<CashBankTrx> findAllByOrderByDocDateDesc();
    List<CashBankTrx> findByCompanyIdOrderByDocDateDesc(Long companyId);
    List<CashBankTrx> findByRemarks(String remarks);
    List<CashBankTrx> findByTenantIdAndCompanyIdAndRemarks(Long tenantId, Long companyId, String remarks);
    List<CashBankTrx> findByTenantIdAndCompanyIdAndRemarksContainingOrderByDocDateDesc(
            Long tenantId, Long companyId, String remarksPart);
}