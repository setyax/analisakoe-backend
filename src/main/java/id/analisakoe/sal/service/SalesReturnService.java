package id.analisakoe.sal.service;

import id.analisakoe.common.BusinessException;
import id.analisakoe.common.PageResponse;
import id.analisakoe.context.ContextService;
import id.analisakoe.core.service.NumberRangeService;
import id.analisakoe.fin.service.AccountDeterminationService;
import id.analisakoe.fin.service.JournalService;
import id.analisakoe.inv.dto.InventoryDtos.TransactionLine;
import id.analisakoe.inv.dto.InventoryDtos.TransactionRequest;
import id.analisakoe.inv.service.InventoryService;
import id.analisakoe.md.entity.Customer;
import id.analisakoe.md.repository.CustomerRepository;
import id.analisakoe.md.repository.ItemRepository;
import id.analisakoe.md.repository.UomRepository;
import id.analisakoe.md.repository.WarehouseRepository;
import id.analisakoe.sal.dto.SalesReturnRequest;
import id.analisakoe.sal.dto.SalesReturnResponse;
import id.analisakoe.sal.entity.SalesReturnDtl;
import id.analisakoe.sal.entity.SalesReturnHdr;
import id.analisakoe.sal.repository.SalesInvoiceRepository;
import id.analisakoe.sal.repository.SalesReturnRepository;
import jakarta.persistence.EntityNotFoundException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class SalesReturnService {

    private static final BigDecimal TAX_RATE = new BigDecimal("0.11");

    private final SalesReturnRepository repo;
    private final InventoryService invService;
    private final JournalService journalService;
    private final ContextService context;
    private final NumberRangeService numberRangeService;
    private final CustomerRepository customerRepo;
    private final WarehouseRepository warehouseRepo;
    private final ItemRepository itemRepo;
    private final UomRepository uomRepo;
    private final SalesInvoiceRepository invoiceRepo;
    private final AccountDeterminationService accDet;

    public SalesReturnService(SalesReturnRepository repo,
                              InventoryService invService,
                              JournalService journalService,
                              ContextService context,
                              NumberRangeService numberRangeService,
                              CustomerRepository customerRepo,
                              WarehouseRepository warehouseRepo,
                              ItemRepository itemRepo,
                              UomRepository uomRepo,
                              SalesInvoiceRepository invoiceRepo,
                              AccountDeterminationService accDet) {
        this.repo = repo;
        this.invService = invService;
        this.journalService = journalService;
        this.context = context;
        this.numberRangeService = numberRangeService;
        this.customerRepo = customerRepo;
        this.warehouseRepo = warehouseRepo;
        this.itemRepo = itemRepo;
        this.uomRepo = uomRepo;
        this.invoiceRepo = invoiceRepo;
        this.accDet = accDet;
    }

    @Transactional(readOnly = true)
    public PageResponse<SalesReturnResponse> list(String search, Pageable pageable) {
        Long tenantId = context.tenantId();
        Long companyId = context.companyId();
        Page<SalesReturnHdr> page = (search == null || search.isBlank())
            ? repo.findByTenantIdAndCompanyId(tenantId, companyId, pageable)
            : repo.search(tenantId, companyId, search.trim(), pageable);

        Set<Long> customerIds = page.getContent().stream()
            .map(SalesReturnHdr::getCustomerId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
        Map<Long, String> customerNames = customerIds.isEmpty()
            ? Collections.emptyMap()
            : customerRepo.findByIdInAndTenantIdAndCompanyId(customerIds, tenantId, companyId).stream()
                .collect(Collectors.toMap(Customer::getId, Customer::getName, (a, b) -> a));

        return PageResponse.of(page.map(e -> SalesReturnResponse.from(e, customerNames.get(e.getCustomerId()))));
    }

    @Transactional(readOnly = true)
    public SalesReturnResponse get(Long id) {
        SalesReturnHdr hdr = owned(id);
        Customer customer = customerRepo.findByIdAndTenantIdAndCompanyIdAndDeletedAtIsNull(
            hdr.getCustomerId(), hdr.getTenantId(), hdr.getCompanyId()).orElse(null);
        return SalesReturnResponse.from(hdr, customer == null ? "-" : customer.getName());
    }

    @Transactional
    public SalesReturnResponse create(SalesReturnRequest req) {
        Long tenantId = context.tenantId();
        Long companyId = context.companyId();

        SalesReturnHdr hdr = new SalesReturnHdr();
        hdr.setTenantId(tenantId);
        hdr.setCompanyId(companyId);
        hdr.setStatus("DRAFT");
        applyRequest(hdr, req, tenantId, companyId);

        hdr.setDocNo(numberRangeService.generate(
            "SALES_RETURN", "SR", req.docDate(), tenantId, companyId));
        return saveAndFlush(hdr);
    }

    /** Kompatibilitas dengan pemanggil lama yang memakai LineReq. */
    @Transactional
    public void create(LocalDate date, Long customerId, Long invoiceId, Long warehouseId,
                       String remarks, List<LineReq> lines) {
        List<SalesReturnRequest.Line> reqLines = lines == null
            ? List.of()
            : lines.stream()
                .map(l -> new SalesReturnRequest.Line(l.itemId(), l.uomId(), l.qty(), l.price()))
                .toList();
        create(new SalesReturnRequest(date, customerId, invoiceId, warehouseId, remarks, reqLines));
    }

    @Transactional
    public SalesReturnResponse update(Long id, SalesReturnRequest req) {
        SalesReturnHdr hdr = owned(id);
        if (!"DRAFT".equalsIgnoreCase(String.valueOf(hdr.getStatus()))) {
            throw new BusinessException("Hanya retur berstatus DRAFT yang bisa diubah.");
        }
        // docNo sengaja immutable: dibuat oleh NumberRange dan dipakai jurnal.
        applyRequest(hdr, req, hdr.getTenantId(), hdr.getCompanyId());
        return saveAndFlush(hdr);
    }

    @Transactional
    public void delete(Long id) {
        SalesReturnHdr hdr = owned(id);
        if (!"DRAFT".equalsIgnoreCase(String.valueOf(hdr.getStatus()))) {
            throw new BusinessException("Hanya retur berstatus DRAFT yang bisa dihapus.");
        }
        try {
            repo.delete(hdr);
            // Flush di sini supaya FK violation menjadi BusinessException, bukan 409 mentah.
            repo.flush();
        } catch (DataIntegrityViolationException ex) {
            throw new BusinessException("Retur tidak bisa dihapus karena masih dipakai transaksi lain.");
        }
    }

    @Transactional
    public void post(Long id) {
        SalesReturnHdr hdr = owned(id);
        if (!"DRAFT".equals(hdr.getStatus())) {
            throw new BusinessException("Hanya Retur DRAFT yang bisa diposting.");
        }

        // 1. Tambah Stok ke Inventory (Mutasi IN)
        List<TransactionLine> invLines = new ArrayList<>();
        for (SalesReturnDtl d : hdr.getDetails()) {
            invLines.add(new TransactionLine(d.getItemId(), d.getUomId(), d.getQty()));
        }
        invService.createTransaction(new TransactionRequest(
            "IN", hdr.getDocDate(), hdr.getWarehouseId(), "Retur Penjualan " + hdr.getDocNo(), invLines));

        // 2. Jurnal Retur Penjualan
        BigDecimal dpp = hdr.getTotalAmount().subtract(hdr.getTaxAmount());
        List<JournalService.JournalLine> lines = new ArrayList<>();
        if (dpp.signum() > 0) {
            lines.add(new JournalService.JournalLine(
                accDet.resolveAccountCode(hdr.getTenantId(), hdr.getCompanyId(), "SALES_RETURN", "SALES_RETURN"),
                dpp, BigDecimal.ZERO, "Retur Penjualan"));
        }
        if (hdr.getTaxAmount() != null && hdr.getTaxAmount().signum() > 0) {
            lines.add(new JournalService.JournalLine(
                accDet.resolveAccountCode(hdr.getTenantId(), hdr.getCompanyId(), "SALES_RETURN", "PPN_KELUARAN"),
                hdr.getTaxAmount(), BigDecimal.ZERO, "Pengurangan PPN"));
        }
        lines.add(new JournalService.JournalLine(
            accDet.resolveAccountCode(hdr.getTenantId(), hdr.getCompanyId(), "SALES_RETURN", "AR"),
            BigDecimal.ZERO, hdr.getTotalAmount(), "Pengurangan Piutang"));
        journalService.createJournal(hdr.getTenantId(), hdr.getCompanyId(), hdr.getDocDate(), "SALES_RETURN",
            "Retur Penjualan " + hdr.getDocNo(), lines);

        hdr.setStatus("POSTED");
        repo.save(hdr);
    }

    /** Unpost: tarik stok kembali dan buat jurnal pembalik. */
    @Transactional
    public void unpost(Long id) {
        SalesReturnHdr hdr = owned(id);
        if (!"POSTED".equals(hdr.getStatus())) {
            throw new BusinessException("Hanya Retur POSTED yang bisa di-unpost.");
        }

        List<TransactionLine> invLines = new ArrayList<>();
        for (SalesReturnDtl d : hdr.getDetails()) {
            invLines.add(new TransactionLine(d.getItemId(), d.getUomId(), d.getQty()));
        }
        invService.createTransaction(new TransactionRequest(
            "OUT", hdr.getDocDate(), hdr.getWarehouseId(),
            "Unpost Retur Penjualan " + hdr.getDocNo(), invLines));

        BigDecimal dpp = hdr.getTotalAmount().subtract(hdr.getTaxAmount());
        List<JournalService.JournalLine> lines = new ArrayList<>();
        lines.add(new JournalService.JournalLine(
            accDet.resolveAccountCode(hdr.getTenantId(), hdr.getCompanyId(), "SALES_RETURN_REVERSE", "AR"),
            hdr.getTotalAmount(), BigDecimal.ZERO, "Piutang Usaha (Reversal Retur)"));
        if (dpp.signum() > 0) {
            lines.add(new JournalService.JournalLine(
                accDet.resolveAccountCode(hdr.getTenantId(), hdr.getCompanyId(), "SALES_RETURN_REVERSE", "SALES_RETURN"),
                BigDecimal.ZERO, dpp, "Retur Penjualan (Reversal)"));
        }
        if (hdr.getTaxAmount() != null && hdr.getTaxAmount().signum() > 0) {
            lines.add(new JournalService.JournalLine(
                accDet.resolveAccountCode(hdr.getTenantId(), hdr.getCompanyId(), "SALES_RETURN_REVERSE", "PPN_KELUARAN"),
                BigDecimal.ZERO, hdr.getTaxAmount(), "PPN Keluaran (Reversal)"));
        }
        journalService.createJournal(hdr.getTenantId(), hdr.getCompanyId(), hdr.getDocDate(), "SALES_RETURN_REVERSE",
            "Unpost Retur Penjualan " + hdr.getDocNo(), lines);

        hdr.setStatus("DRAFT");
        repo.save(hdr);
    }

    private SalesReturnHdr owned(Long id) {
        return repo.findByIdAndTenantIdAndCompanyId(id, context.tenantId(), context.companyId())
            .orElseThrow(() -> new EntityNotFoundException(
                "Retur penjualan tidak ditemukan pada company aktif: " + id));
    }

    private SalesReturnResponse saveAndFlush(SalesReturnHdr hdr) {
        Customer customer = customerRepo.findByIdAndTenantIdAndCompanyIdAndDeletedAtIsNull(
            hdr.getCustomerId(), hdr.getTenantId(), hdr.getCompanyId()).orElse(null);
        try {
            return SalesReturnResponse.from(repo.saveAndFlush(hdr), customer == null ? "-" : customer.getName());
        } catch (DataIntegrityViolationException ex) {
            throw new BusinessException("Gagal menyimpan retur penjualan. Periksa referensi dan nomor dokumen.");
        }
    }

    /** Validasi referensi + hitung ulang total; dipakai create dan update. */
    private void applyRequest(SalesReturnHdr hdr, SalesReturnRequest req, Long tenantId, Long companyId) {
        if (req == null || req.docDate() == null) {
            throw new BusinessException("Tanggal retur wajib");
        }
        if (req.lines() == null || req.lines().isEmpty()) {
            throw new BusinessException("Minimal 1 item diretur");
        }

        requireCustomer(tenantId, companyId, req.customerId());
        requireWarehouse(tenantId, companyId, req.warehouseId());
        if (req.salesInvoiceId() != null) {
            requireInvoice(tenantId, companyId, req.salesInvoiceId());
        }

        List<ValidatedLine> validated = new ArrayList<>();
        for (SalesReturnRequest.Line l : req.lines()) {
            if (l.qty() == null || l.qty().compareTo(BigDecimal.ZERO) <= 0) {
                throw new BusinessException("Qty retur harus lebih dari nol.");
            }
            if (l.price() == null || l.price().signum() < 0) {
                throw new BusinessException("Harga retur tidak boleh negatif.");
            }
            requireItem(tenantId, l.itemId());
            requireUom(tenantId, l.uomId());
            validated.add(new ValidatedLine(l.itemId(), l.uomId(), l.qty(), l.price()));
        }

        hdr.setDocDate(req.docDate());
        hdr.setCustomerId(req.customerId());
        hdr.setSalesInvoiceId(req.salesInvoiceId());
        hdr.setWarehouseId(req.warehouseId());
        hdr.setRemarks(req.remarks());

        hdr.getDetails().clear();
        BigDecimal total = BigDecimal.ZERO;
        for (ValidatedLine l : validated) {
            SalesReturnDtl d = new SalesReturnDtl();
            d.setItemId(l.itemId());
            d.setUomId(l.uomId());
            d.setQty(l.qty());
            d.setPrice(l.price());
            BigDecimal lineTotal = l.qty().multiply(l.price());
            d.setTotal(lineTotal);
            hdr.addDetail(d);
            total = total.add(lineTotal);
        }

        // Mode pajak: EXCLUDE (harga belum termasuk pajak), INCLUDE (harga sudah
        // termasuk pajak), NONE (tanpa pajak). Sesuai pola tax_type di Sales Invoice.
        String taxType = normalizeTaxType(req.taxType());
        BigDecimal tax = BigDecimal.ZERO;
        BigDecimal grandTotal;
        if ("INCLUDE".equals(taxType)) {
            // Harga baris sudah termasuk PPN: DPP = total / 1,11; PPN = total - DPP.
            BigDecimal dpp = total.divide(BigDecimal.ONE.add(TAX_RATE), 2, java.math.RoundingMode.HALF_UP);
            tax = total.subtract(dpp);
            grandTotal = total;
        } else if ("NONE".equals(taxType)) {
            grandTotal = total;
        } else {
            taxType = "EXCLUDE";
            tax = total.multiply(TAX_RATE);
            grandTotal = total.add(tax);
        }
        hdr.setTaxType(taxType);
        hdr.setTotalAmount(grandTotal);
        hdr.setTaxAmount(tax);
    }

    private String normalizeTaxType(String v) {
        if (v == null || v.isBlank()) return "EXCLUDE";
        return switch (v.trim().toUpperCase()) {
            case "INCLUDE" -> "INCLUDE";
            case "NONE", "NOTAX", "NO_TAX" -> "NONE";
            default -> "EXCLUDE";
        };
    }

    private void requireCustomer(Long tenantId, Long companyId, Long id) {
        if (id == null) throw new BusinessException("Customer wajib");
        customerRepo.findByIdAndTenantIdAndCompanyIdAndDeletedAtIsNull(id, tenantId, companyId)
            .orElseThrow(() -> new EntityNotFoundException("Customer tidak ditemukan pada company aktif: " + id));
    }

    private void requireWarehouse(Long tenantId, Long companyId, Long id) {
        if (id == null) throw new BusinessException("Gudang penerima wajib");
        warehouseRepo.findByIdAndTenantIdAndCompanyId(id, tenantId, companyId)
            .orElseThrow(() -> new EntityNotFoundException("Gudang tidak ditemukan pada company aktif: " + id));
    }

    private void requireInvoice(Long tenantId, Long companyId, Long id) {
        invoiceRepo.findByIdAndTenantIdAndCompanyId(id, tenantId, companyId)
            .orElseThrow(() -> new EntityNotFoundException("Invoice tidak ditemukan pada company aktif: " + id));
    }

    private void requireItem(Long tenantId, Long id) {
        if (id == null) throw new BusinessException("Item wajib");
        itemRepo.findByIdAndTenantIdAndDeletedAtIsNull(id, tenantId)
            .orElseThrow(() -> new EntityNotFoundException("Item tidak ditemukan: " + id));
    }

    private void requireUom(Long tenantId, Long id) {
        if (id == null) throw new BusinessException("UoM wajib");
        uomRepo.findByIdAndTenantId(id, tenantId)
            .orElseThrow(() -> new EntityNotFoundException("UoM tidak ditemukan: " + id));
    }

    private record ValidatedLine(Long itemId, Long uomId, BigDecimal qty, BigDecimal price) {}

    public record LineReq(Long itemId, Long uomId, BigDecimal qty, BigDecimal price) {}
}
