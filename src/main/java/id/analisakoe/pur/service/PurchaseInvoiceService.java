package id.analisakoe.pur.service;

import id.analisakoe.context.ContextService;
import org.springframework.beans.factory.annotation.Autowired;
import id.analisakoe.core.service.NumberRangeService;

import id.analisakoe.common.BusinessException;
import id.analisakoe.fin.service.JournalService;
import id.analisakoe.pur.entity.*;
import id.analisakoe.pur.repository.*;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@Service
public class PurchaseInvoiceService {

    @PersistenceContext
    private EntityManager em;

    @Autowired
    private ContextService context;

    @Autowired
    private NumberRangeService numberRangeService;
    private final PurchaseInvoiceRepository invRepo;
    private final GrnRepository grnRepo;
    private final PurchaseOrderRepository poRepo;
    private final JournalService journalService;
    private final id.analisakoe.fin.service.AccountDeterminationService accDet;
    private final id.analisakoe.fin.service.FiscalPeriodGuardService fiscalPeriodGuard;

    public PurchaseInvoiceService(PurchaseInvoiceRepository invRepo, GrnRepository grnRepo, PurchaseOrderRepository poRepo, JournalService journalService,
                                  id.analisakoe.fin.service.AccountDeterminationService accDet,
                                  id.analisakoe.fin.service.FiscalPeriodGuardService fiscalPeriodGuard)  {
        this.invRepo = invRepo;
        this.grnRepo = grnRepo;
        this.poRepo = poRepo;
        this.journalService = journalService;
        this.accDet = accDet;
        this.fiscalPeriodGuard = fiscalPeriodGuard;
    }

    @Transactional
    public void createFromGrn(Long grnId, String supplierInvoiceNo, LocalDate invDate, LocalDate dueDate, String remarks) {
        GrnHdr grn = grnRepo.findByIdAndTenantIdAndCompanyId(grnId, context.tenantId(), context.companyId())
            .orElseThrow(() -> new BusinessException("GRN tidak ditemukan pada company aktif."));
        
        // Cek apakah GRN sudah memiliki Invoice aktif
        List<PurchaseInvoiceHdr> existing = invRepo.findByTenantIdAndCompanyIdAndGrnIdAndStatusNot(
            context.tenantId(), context.companyId(), grnId, "VOID");
        if (!existing.isEmpty()) {
            throw new BusinessException("GRN ini sudah ditagih. Silakan Void Invoice sebelumnya jika ingin membuat ulang.");
        }
        
        // Ambil PO untuk mendapatkan harga
        PurchaseOrderHdr po = poRepo.findByIdAndTenantIdAndCompanyId(
            grn.getPoId(), grn.getTenantId(), grn.getCompanyId()).orElse(null);

        PurchaseInvoiceHdr hdr = new PurchaseInvoiceHdr();
        hdr.setTenantId(context.tenantId()); hdr.setCompanyId(context.companyId());
        hdr.setDocNo(numberRangeService.generate("PURCHASE_INVOICE", "PI", invDate,
            context.tenantId(), context.companyId()));
        hdr.setSupplierInvoiceNo(supplierInvoiceNo);
        hdr.setInvoiceDate(invDate); hdr.setDueDate(dueDate);
        hdr.setGrnId(grnId);
        hdr.setRemarks(remarks);
        hdr.setStatus("DRAFT");
        hdr.setSupplierId(po != null ? po.getSupplierId() : 1L);
        
        BigDecimal total = BigDecimal.ZERO;
        for (var gDtl : grn.getDetails()) {
            PurchaseInvoiceDtl d = new PurchaseInvoiceDtl();
            d.setItemId(gDtl.getItemId());
            d.setUomId(gDtl.getUomId());
            d.setQty(gDtl.getQtyReceived());
            
            // Cari harga dari PO berdasarkan Item ID
            BigDecimal price = BigDecimal.ZERO;
            if (po != null) {
                price = po.getDetails().stream()
                    .filter(pDtl -> pDtl.getItemId().equals(gDtl.getItemId()))
                    .map(PurchaseOrderDtl::getPrice)
                    .findFirst()
                    .orElse(BigDecimal.ZERO);
            }
            
            d.setPrice(price);
            BigDecimal lineTotal = gDtl.getQtyReceived().multiply(price);
            d.setTotal(lineTotal);
            
            hdr.addDetail(d);
            total = total.add(lineTotal);
        }
        hdr.setTotalAmount(total);
        // Bawa pajak dari PO (untuk posting PPN Masukan saat invoice di-posting)
        if (po != null && po.getTaxType() != null && po.getTaxAmount() != null
                && !"NO_TAX".equalsIgnoreCase(po.getTaxType())
                && po.getTaxAmount().compareTo(BigDecimal.ZERO) > 0) {
            hdr.setTaxType(po.getTaxType());
            hdr.setTaxAmount(po.getTaxAmount());
            if ("EXCLUDE".equalsIgnoreCase(po.getTaxType())) {
                hdr.setTotalAmount(total.add(po.getTaxAmount()));
            }
        }
        invRepo.save(hdr);
    }

    /** Alias untuk posting Purchase Invoice (delegasi ke {@link #postInvoice(Long)}). */
    @Transactional
    public void post(Long id) {
        postInvoice(id);
    }

    @Transactional
    public void postInvoice(Long invId) {
        PurchaseInvoiceHdr hdr = invRepo.findByIdAndTenantIdAndCompanyId(invId, context.tenantId(), context.companyId())
            .orElseThrow(() -> new BusinessException("Invoice tidak ditemukan"));
        if (!"DRAFT".equals(hdr.getStatus())) throw new BusinessException("Hanya Invoice DRAFT yang bisa di-posting.");

        // === FISCAL PERIOD GUARD — sebelum status berubah POSTED ===
        fiscalPeriodGuard.assertOpen(hdr.getTenantId(), hdr.getCompanyId(),
            hdr.getInvoiceDate(), "AP_INVOICE", hdr.getDocNo());

        var lines = buildPurchaseJournalLines(hdr);

        journalService.createJournal(hdr.getTenantId(), hdr.getCompanyId(), hdr.getInvoiceDate(), "PURCHASE",
            "Auto-Journal Purchase Invoice " + hdr.getDocNo(), "PURCHASE_INVOICE", hdr.getId(), lines);

        hdr.setStatus("POSTED");
        invRepo.save(hdr);
    }

    /**
     * Bentuk ulang jurnal PURCHASE untuk Purchase Invoice berstatus POSTED
     * yang belum memiliki jurnal aktif di fin.journal_hdr, sesuai tanggal invoice aslinya.
     */
    @Transactional
    public void repostMissingJournal(Long invoiceId) {
        PurchaseInvoiceHdr hdr = invRepo.findByIdAndTenantIdAndCompanyId(invoiceId, context.tenantId(), context.companyId())
            .orElseThrow(() -> new BusinessException("Invoice tidak ditemukan"));
        if (!"POSTED".equals(hdr.getStatus())) {
            throw new BusinessException("Hanya Invoice berstatus POSTED yang dapat di-repost jurnalnya.");
        }

        // Validasi periode akuntansi tanggal invoice asli masih OPEN
        fiscalPeriodGuard.assertOpen(hdr.getTenantId(), hdr.getCompanyId(),
            hdr.getInvoiceDate(), "AP_INVOICE", hdr.getDocNo());

        // Cegah duplikasi jurnal aktif pada buku besar
        if (hasActivePurchaseJournal(hdr)) {
            throw new BusinessException("Invoice " + hdr.getDocNo() + " sudah memiliki jurnal aktif di fin.journal_hdr.");
        }

        var lines = buildPurchaseJournalLines(hdr);
        journalService.createJournal(hdr.getTenantId(), hdr.getCompanyId(), hdr.getInvoiceDate(), "PURCHASE",
            "Auto-Journal Purchase Invoice " + hdr.getDocNo() + " (Repost)", "PURCHASE_INVOICE", hdr.getId(), lines);
    }

    private boolean hasActivePurchaseJournal(PurchaseInvoiceHdr hdr) {
        Long count = ((Number) em.createNativeQuery("""
                SELECT COUNT(*)
                FROM fin.journal_hdr j
                WHERE j.tenant_id = :tenantId
                  AND j.company_id = :companyId
                  AND j.journal_type IN ('PURCHASE', 'AP_INVOICE')
                  AND j.status = 'POSTED'
                  AND (
                      (j.ref_type IN ('PURCHASE_INVOICE', 'AP_INVOICE') AND j.ref_id = :invId)
                      OR j.remarks LIKE :docPattern
                  )
                """)
            .setParameter("tenantId", hdr.getTenantId())
            .setParameter("companyId", hdr.getCompanyId())
            .setParameter("invId", hdr.getId())
            .setParameter("docPattern", "%" + hdr.getDocNo() + "%")
            .getSingleResult()).longValue();
        return count > 0;
    }

    private List<JournalService.JournalLine> buildPurchaseJournalLines(PurchaseInvoiceHdr hdr) {
        String grIr = accDet.resolveAccountCode(hdr.getTenantId(), hdr.getCompanyId(), "AP_INVOICE", "GR_IR_CLEARING");
        String ap   = accDet.resolveAccountCode(hdr.getTenantId(), hdr.getCompanyId(), "AP_INVOICE", "AP");

        boolean hasTax = hdr.getTaxAmount() != null
            && hdr.getTaxAmount().compareTo(BigDecimal.ZERO) > 0
            && hdr.getTaxType() != null && !"NO_TAX".equalsIgnoreCase(hdr.getTaxType());
        String ppn = hasTax
            ? accDet.resolveAccountCode(hdr.getTenantId(), hdr.getCompanyId(), "AP_INVOICE", "PPN_MASUKAN")
            : null;

        // total_amount pada header invoice sudah mencakup PPN (DPP + PPN)
        BigDecimal apTotal = hdr.getTotalAmount() != null ? hdr.getTotalAmount() : BigDecimal.ZERO;
        BigDecimal tax = hasTax ? hdr.getTaxAmount() : BigDecimal.ZERO;
        BigDecimal dpp = apTotal.subtract(tax);
        if (dpp.signum() <= 0) {
            throw new BusinessException("Nominal DPP Purchase Invoice " + hdr.getDocNo() + " tidak valid (" + dpp + ").");
        }

        var lines = new java.util.ArrayList<JournalService.JournalLine>();
        lines.add(new JournalService.JournalLine(grIr, dpp, BigDecimal.ZERO, "GR/IR Clearing (penyelesaian)"));
        if (hasTax) {
            lines.add(new JournalService.JournalLine(ppn, tax, BigDecimal.ZERO, "PPN Masukan"));
        }
        lines.add(new JournalService.JournalLine(ap, BigDecimal.ZERO, apTotal, "Hutang Usaha"));
        return lines;
    }

    private List<JournalService.JournalLine> buildPurchaseReversalLines(PurchaseInvoiceHdr hdr, String trxKey, String suffix) {
        String revAp   = accDet.resolveAccountCode(hdr.getTenantId(), hdr.getCompanyId(), trxKey, "AP");
        String revGrIr = accDet.resolveAccountCode(hdr.getTenantId(), hdr.getCompanyId(), trxKey, "GR_IR_CLEARING");

        boolean hasTax = hdr.getTaxAmount() != null
            && hdr.getTaxAmount().compareTo(BigDecimal.ZERO) > 0
            && hdr.getTaxType() != null && !"NO_TAX".equalsIgnoreCase(hdr.getTaxType());
        String revPpn = hasTax
            ? accDet.resolveAccountCode(hdr.getTenantId(), hdr.getCompanyId(), trxKey, "PPN_MASUKAN")
            : null;

        BigDecimal apTotal = hdr.getTotalAmount() != null ? hdr.getTotalAmount() : BigDecimal.ZERO;
        BigDecimal tax = hasTax ? hdr.getTaxAmount() : BigDecimal.ZERO;
        BigDecimal dpp = apTotal.subtract(tax);

        var lines = new java.util.ArrayList<JournalService.JournalLine>();
        lines.add(new JournalService.JournalLine(revAp, apTotal, BigDecimal.ZERO, "Hutang Usaha (" + suffix + ")"));
        lines.add(new JournalService.JournalLine(revGrIr, BigDecimal.ZERO, dpp, "GR/IR Clearing (" + suffix + ")"));
        if (hasTax) {
            lines.add(new JournalService.JournalLine(revPpn, BigDecimal.ZERO, tax, "PPN Masukan (" + suffix + ")"));
        }
        return lines;
    }

    @Transactional
    public void updateInvoice(Long id, LocalDate dueDate, String remarks) {
        PurchaseInvoiceHdr hdr = invRepo.findByIdAndTenantIdAndCompanyId(id, context.tenantId(), context.companyId()).orElseThrow(() -> new BusinessException("Invoice tidak ditemukan"));
        if (!"DRAFT".equals(hdr.getStatus())) throw new BusinessException("Hanya Invoice DRAFT yang bisa diedit.");
        
        hdr.setDueDate(dueDate);
        hdr.setRemarks(remarks);
        invRepo.save(hdr);
    }

    @Transactional
    public void unpostInvoice(Long id) {
        PurchaseInvoiceHdr hdr = invRepo.findByIdAndTenantIdAndCompanyId(id, context.tenantId(), context.companyId()).orElseThrow(() -> new BusinessException("Invoice tidak ditemukan"));
        if (!"POSTED".equals(hdr.getStatus())) throw new BusinessException("Hanya Invoice POSTED yang bisa di-Unpost.");

        var revLines = buildPurchaseReversalLines(hdr, "AP_INVOICE_REVERSAL", "Reversal");

        journalService.createJournal(hdr.getTenantId(), hdr.getCompanyId(), hdr.getInvoiceDate(), "REVERSE",
            "Unpost Purchase Invoice " + hdr.getDocNo(), "PURCHASE_INVOICE_UNPOST", hdr.getId(), revLines);

        hdr.setStatus("DRAFT");
        invRepo.save(hdr);
    }
    @Transactional
    public void voidInvoice(Long id) {
        PurchaseInvoiceHdr hdr = invRepo.findByIdAndTenantIdAndCompanyId(id, context.tenantId(), context.companyId()).orElseThrow(() -> new BusinessException("Invoice tidak ditemukan"));
        if ("VOID".equals(hdr.getStatus())) throw new BusinessException("Invoice sudah VOID.");

        // Jika invoice sudah POSTED, buat jurnal pembalik
        if ("POSTED".equals(hdr.getStatus())) {
            var vLines = buildPurchaseReversalLines(hdr, "AP_INVOICE_VOID", "Void");

            journalService.createJournal(hdr.getTenantId(), hdr.getCompanyId(), hdr.getInvoiceDate(), "REVERSE",
                "Void Purchase Invoice " + hdr.getDocNo(), "PURCHASE_INVOICE_VOID", hdr.getId(), vLines);
        }

        hdr.setStatus("VOID");
        invRepo.save(hdr);
    }
	
	    @org.springframework.transaction.annotation.Transactional
    public void deleteInvoice(Long id) {
        PurchaseInvoiceHdr inv = invRepo.findByIdAndTenantIdAndCompanyId(id, context.tenantId(), context.companyId())
            .orElseThrow(() -> new BusinessException("Invoice tidak ditemukan"));
        if (!"DRAFT".equals(inv.getStatus())) {
            throw new BusinessException("Hanya Invoice berstatus DRAFT yang bisa dihapus.");
        }
        invRepo.delete(inv);
    }
}