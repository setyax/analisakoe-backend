package id.analisakoe.md.service;

import id.analisakoe.common.BusinessException;
import id.analisakoe.common.PageResponse;
import id.analisakoe.context.ContextService;
import id.analisakoe.md.dto.ItemCategoryRequest;
import id.analisakoe.md.dto.ItemCategoryResponse;
import id.analisakoe.md.entity.ItemCategory;
import id.analisakoe.md.repository.ItemCategoryRepository;
import id.analisakoe.md.repository.ItemRepository;
import jakarta.persistence.EntityNotFoundException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class ItemCategoryService {

    private final ItemCategoryRepository repo;
    private final ItemRepository itemRepo;
    private final ContextService context;

    public ItemCategoryService(ItemCategoryRepository repo, ItemRepository itemRepo, ContextService context) {
        this.repo = repo;
        this.itemRepo = itemRepo;
        this.context = context;
    }

    @Transactional(readOnly = true)
    public PageResponse<ItemCategoryResponse> list(String search, Pageable pageable) {
        Long tenantId = context.tenantId();
        Page<ItemCategory> page = (search == null || search.isBlank())
            ? repo.findByTenantId(tenantId, pageable)
            : repo.findByTenantIdAndNameContainingIgnoreCase(tenantId, search.trim(), pageable);

        Set<Long> parentIds = page.getContent().stream()
            .map(ItemCategory::getParentId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());

        Map<Long, String> parentNames = parentIds.isEmpty()
            ? Collections.emptyMap()
            : repo.findByIdInAndTenantId(parentIds, tenantId).stream()
                .collect(Collectors.toMap(ItemCategory::getId, ItemCategory::getName));

        return PageResponse.of(page.map(e -> ItemCategoryResponse.from(e, parentNames.get(e.getParentId()))));
    }

    @Transactional(readOnly = true)
    public List<ItemCategoryResponse> listParents(Long excludeId) {
        Long tenantId = context.tenantId();
        return repo.findByTenantIdOrderByNameAsc(tenantId).stream()
            .filter(e -> excludeId == null || !excludeId.equals(e.getId()))
            .map(ItemCategoryResponse::from)
            .toList();
    }

    @Transactional(readOnly = true)
    public ItemCategoryResponse get(Long id) {
        Long tenantId = context.tenantId();
        ItemCategory e = repo.findByIdAndTenantId(id, tenantId)
            .orElseThrow(() -> new EntityNotFoundException("Kategori item tidak ditemukan: " + id));
        return ItemCategoryResponse.from(e, parentName(tenantId, e.getParentId()));
    }

    @Transactional
    public ItemCategoryResponse create(ItemCategoryRequest req) {
        Long tenantId = context.tenantId();
        String code = normalizeCode(req.code());
        String name = req.name().trim();

        if (repo.existsByTenantIdAndCode(tenantId, code)) {
            throw new BusinessException("Kode kategori item sudah dipakai: " + code);
        }

        Long parentId = requireParent(tenantId, req.parentId());
        ItemCategory e = new ItemCategory();
        e.setTenantId(tenantId);
        e.setCode(code);
        e.setName(name);
        e.setParentId(parentId);

        try {
            // saveAndFlush membuat pelanggaran UNIQUE (tenant_id, code) terlihat di sini,
            // bukan sebagai 500 saat commit. Ini menutup race create bersamaan.
            return ItemCategoryResponse.from(repo.saveAndFlush(e), parentName(tenantId, parentId));
        } catch (DataIntegrityViolationException ex) {
            throw new BusinessException("Kode kategori item sudah dipakai: " + code);
        }
    }

    @Transactional
    public ItemCategoryResponse update(Long id, ItemCategoryRequest req) {
        Long tenantId = context.tenantId();
        ItemCategory e = repo.findByIdAndTenantId(id, tenantId)
            .orElseThrow(() -> new EntityNotFoundException("Kategori item tidak ditemukan: " + id));

        Long parentId = requireParent(tenantId, req.parentId());
        if (parentId != null) {
            if (parentId.equals(id)) {
                throw new BusinessException("Kategori tidak boleh menjadi parent dirinya sendiri");
            }
            if (repo.isAncestorOfProposedParent(tenantId, id, parentId)) {
                throw new BusinessException("Parent tidak boleh berada di bawah kategori ini (hierarki akan membentuk siklus)");
            }
        }

        // Kode sengaja immutable: mengubah kode saat update membuka race duplicate
        // dan berpotensi memutus referensi category_id pada md.item.
        e.setName(req.name().trim());
        e.setParentId(parentId);

        try {
            return ItemCategoryResponse.from(repo.saveAndFlush(e), parentName(tenantId, parentId));
        } catch (DataIntegrityViolationException ex) {
            throw new BusinessException("Gagal menyimpan perubahan kategori item");
        }
    }

    @Transactional
    public void delete(Long id) {
        Long tenantId = context.tenantId();
        ItemCategory e = repo.findByIdAndTenantId(id, tenantId)
            .orElseThrow(() -> new EntityNotFoundException("Kategori item tidak ditemukan: " + id));

        if (repo.existsByTenantIdAndParentId(tenantId, id)) {
            throw new BusinessException("Kategori masih memiliki sub-kategori dan tidak bisa dihapus");
        }
        if (itemRepo.existsByTenantIdAndCategoryId(tenantId, id)) {
            throw new BusinessException("Kategori masih dipakai item dan tidak bisa dihapus");
        }

        try {
            // Flush di sini supaya pelanggaran FK dari transaksi paralel
            // (item/sub-kategori baru) terlihat sebagai BusinessException,
            // bukan 409 dengan pesan DB mentah saat commit.
            repo.delete(e);
            repo.flush();
        } catch (DataIntegrityViolationException ex) {
            throw new BusinessException("Kategori masih dipakai item atau sub-kategori dan tidak bisa dihapus");
        }
    }

    private Long requireParent(Long tenantId, Long parentId) {
        if (parentId == null) return null;
        return repo.findByIdAndTenantId(parentId, tenantId)
            .orElseThrow(() -> new EntityNotFoundException("Parent kategori tidak ditemukan: " + parentId))
            .getId();
    }

    private String parentName(Long tenantId, Long parentId) {
        if (parentId == null) return null;
        return repo.findByIdAndTenantId(parentId, tenantId)
            .map(ItemCategory::getName)
            .orElse(null);
    }

    private static String normalizeCode(String raw) {
        return raw.trim().toUpperCase(Locale.ROOT);
    }
}
