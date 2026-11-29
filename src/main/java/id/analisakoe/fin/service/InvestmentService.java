package id.analisakoe.fin.service;

import id.analisakoe.common.BusinessException;
import id.analisakoe.common.PageResponse;
import id.analisakoe.context.ContextService;
import id.analisakoe.fin.dto.InvestmentRequest;
import id.analisakoe.fin.dto.InvestmentResponse;
import id.analisakoe.fin.entity.Investment;
import id.analisakoe.fin.repository.InvestmentRepository;
import jakarta.persistence.EntityNotFoundException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** CRUD investasi. Semua akses terikat tenant + company aktif (mode strict). */
@Service
public class InvestmentService {

    private final InvestmentRepository repo;
    private final ContextService context;

    public InvestmentService(InvestmentRepository repo, ContextService context) {
        this.repo = repo;
        this.context = context;
    }

    @Transactional(readOnly = true)
    public PageResponse<InvestmentResponse> list(String search, Pageable pageable) {
        Long tenantId = context.tenantId();
        Long companyId = context.companyId();
        Page<Investment> page = (search == null || search.isBlank())
            ? repo.findByTenantIdAndCompanyId(tenantId, companyId, pageable)
            : repo.search(tenantId, companyId, search.trim(), pageable);
        return PageResponse.of(page.map(InvestmentResponse::from));
    }

    @Transactional(readOnly = true)
    public InvestmentResponse get(Long id) {
        return InvestmentResponse.from(owned(id));
    }

    @Transactional
    public InvestmentResponse create(InvestmentRequest req) {
        Long tenantId = context.tenantId();
        Long companyId = context.companyId();
        String code = normalizeCode(req.code());
        if (repo.existsByTenantIdAndCompanyIdAndCode(tenantId, companyId, code)) {
            throw new BusinessException("Kode investasi sudah dipakai pada company aktif: " + code);
        }

        Investment inv = new Investment();
        inv.setTenantId(tenantId);
        inv.setCompanyId(companyId);
        apply(inv, req, code);
        return saveAndFlush(inv);
    }

    @Transactional
    public InvestmentResponse update(Long id, InvestmentRequest req) {
        Investment inv = owned(id);
        String code = normalizeCode(req.code());
        if (!code.equals(inv.getCode())
                && repo.existsByTenantIdAndCompanyIdAndCode(inv.getTenantId(), inv.getCompanyId(), code)) {
            throw new BusinessException("Kode investasi sudah dipakai pada company aktif: " + code);
        }
        if ("SOLD".equalsIgnoreCase(inv.getStatus())) {
            throw new BusinessException("Investasi dengan status SOLD tidak bisa diubah.");
        }
        apply(inv, req, code);
        return saveAndFlush(inv);
    }

    @Transactional
    public void delete(Long id) {
        Investment inv = owned(id);
        if ("SOLD".equalsIgnoreCase(inv.getStatus())) {
            throw new BusinessException("Investasi dengan status SOLD tidak bisa dihapus.");
        }
        try {
            repo.delete(inv);
            // Flush supaya FK violation diterjemahkan ke pesan aman, bukan 409 mentah.
            repo.flush();
        } catch (DataIntegrityViolationException ex) {
            throw new BusinessException("Investasi tidak bisa dihapus karena masih dipakai transaksi lain.");
        }
    }

    private Investment owned(Long id) {
        return repo.findByIdAndTenantIdAndCompanyId(id, context.tenantId(), context.companyId())
            .orElseThrow(() -> new EntityNotFoundException(
                "Investasi tidak ditemukan pada company aktif: " + id));
    }

    private InvestmentResponse saveAndFlush(Investment inv) {
        try {
            return InvestmentResponse.from(repo.saveAndFlush(inv));
        } catch (DataIntegrityViolationException ex) {
            throw new BusinessException("Gagal menyimpan investasi. Periksa kode dan referensi data.");
        }
    }

    private void apply(Investment inv, InvestmentRequest req, String code) {
        inv.setCode(code);
        inv.setName(req.name() == null ? null : req.name().trim());
        inv.setAcquisitionDate(req.acquisitionDate());
        inv.setBookValue(req.bookValue());
        inv.setLastFairValue(req.lastFairValue());
        inv.setStatus(req.status() == null ? "ACTIVE" : req.status().trim().toUpperCase());
    }

    private String normalizeCode(String code) {
        if (code == null || code.isBlank()) {
            throw new BusinessException("Kode investasi wajib");
        }
        return code.trim().toUpperCase();
    }
}
