package id.analisakoe.sal.repository;

import id.analisakoe.sal.entity.SalesReturnHdr;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface SalesReturnRepository extends JpaRepository<SalesReturnHdr, Long> {

    List<SalesReturnHdr> findAllByOrderByDocDateDesc();

    Optional<SalesReturnHdr> findByIdAndTenantIdAndCompanyId(Long id, Long tenantId, Long companyId);

    Page<SalesReturnHdr> findByTenantIdAndCompanyId(Long tenantId, Long companyId, Pageable pageable);

    /** Pencarian doc_no/remarks tetap terikat tenant + company aktif. */
    @Query("""
        select h from SalesReturnHdr h
        where h.tenantId = :tenantId
          and h.companyId = :companyId
          and (:search is null or :search = ''
               or lower(coalesce(h.docNo, '')) like lower(concat('%', :search, '%'))
               or lower(coalesce(h.remarks, '')) like lower(concat('%', :search, '%')))
        """)
    Page<SalesReturnHdr> search(@Param("tenantId") Long tenantId,
                                @Param("companyId") Long companyId,
                                @Param("search") String search,
                                Pageable pageable);
}
