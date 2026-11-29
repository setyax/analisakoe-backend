package id.analisakoe.md.repository;

import id.analisakoe.md.entity.ItemCategory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ItemCategoryRepository extends JpaRepository<ItemCategory, Long> {

    Page<ItemCategory> findByTenantId(Long tenantId, Pageable pageable);

    Page<ItemCategory> findByTenantIdAndNameContainingIgnoreCase(Long tenantId, String name, Pageable pageable);

    List<ItemCategory> findByTenantIdOrderByNameAsc(Long tenantId);

    List<ItemCategory> findByIdInAndTenantId(Collection<Long> ids, Long tenantId);

    Optional<ItemCategory> findByIdAndTenantId(Long id, Long tenantId);

    boolean existsByTenantIdAndCode(Long tenantId, String code);

    boolean existsByTenantIdAndParentId(Long tenantId, Long parentId);

    /**
     * True bila categoryId ternyata merupakan ancestor dari parentId yang diusulkan.
     * Memindahkan categoryId ke bawah parent tersebut akan membentuk siklus.
     * Depth dibatasi agar data lama yang sudah rusak tidak menggantungkan request.
     */
    @Query(value = """
        WITH RECURSIVE chain (id, parent_id, depth) AS (
            SELECT id, parent_id, 1
              FROM md.item_category
             WHERE tenant_id = :tenantId AND id = :parentId
            UNION ALL
            SELECT c.id, c.parent_id, chain.depth + 1
              FROM md.item_category c
              JOIN chain ON c.id = chain.parent_id
             WHERE c.tenant_id = :tenantId AND chain.depth < 64
        )
        SELECT EXISTS (SELECT 1 FROM chain WHERE id = :categoryId)
        """, nativeQuery = true)
    boolean isAncestorOfProposedParent(@Param("tenantId") Long tenantId,
                                       @Param("categoryId") Long categoryId,
                                       @Param("parentId") Long parentId);
}
