package id.analisakoe.fin.repository;

import id.analisakoe.fin.entity.Investment;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface InvestmentRepository extends JpaRepository<Investment, Long> {

    Page<Investment> findByTenantIdAndCompanyId(Long tenantId, Long companyId, Pageable pageable);

    @Query("""
        select i from Investment i
        where i.tenantId = :tenantId
          and i.companyId = :companyId
          and (:search is null or :search = ''
               or lower(coalesce(i.code, '')) like lower(concat('%', :search, '%'))
               or lower(coalesce(i.name, '')) like lower(concat('%', :search, '%')))
        """)
    Page<Investment> search(@Param("tenantId") Long tenantId,
                            @Param("companyId") Long companyId,
                            @Param("search") String search,
                            Pageable pageable);

    Optional<Investment> findByIdAndTenantIdAndCompanyId(Long id, Long tenantId, Long companyId);

    boolean existsByTenantIdAndCompanyIdAndCode(Long tenantId, Long companyId, String code);
}
