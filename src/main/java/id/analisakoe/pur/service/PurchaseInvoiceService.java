package id.analisakoe.pur.service;

import id.analisakoe.context.ContextService;
import org.springframework.beans.factory.annotation.Autowired;
import id.analisakoe.core.service.NumberRangeService;

import id.analisakoe.common.BusinessException;
import id.analisakoe.fin.service.JournalService;
import id.analisakoe.pur.entity.*;
import id.analisakoe.pur.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@Service
public class PurchaseInvoiceService {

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
        }
        invRepo.save(hdr);
    }

    @Transactional
    public void postInvoice(Long invId) {
        PurchaseInvoiceHdr hdr = invRepo.findByIdAndTenantIdAndCompanyId(invId, context.tenantId(), context.companyId()).orElseThrow(() -> new BusinessException("Invoice tidak ditemukan"));
        if (!"DRAFT".equals(hdr.getStatus())) throw new BusinessException("Hanya Invoice DRAFT yang bisa di-posting.");

        // === FISCAL PERIOD GUARD — sebelum status berubah POSTED ===
        fiscalPeriodGuard.assertOpen(hdr.getTenantId(), hdr.getCompanyId(),
            hdr.getInvoiceDate(), "AP_INVOICE", hdr.getDocNo());

        // Account determination (OBYC): AP_INVOICE -> GR_IR_CLEARING + AP (+ PPN_MASUKAN)
        String grIr = accDet.resolveAccountCode(hdr.getTenantId(), hdr.getCompanyId(), "AP_INVOICE", "GR_IR_CLEARING");
        String ap   = accDet.resolveAccountCode(hdr.getTenantId(), hdr.getCompanyId(), "AP_INVOICE", "AP");

        boolean hasTax = hdr.getTaxAmount() != null
            && hdr.getTaxAmount().compareTo(BigDecimal.ZERO) > 0
            && hdr.getTaxType() != null && !"NO_TAX".equalsIgnoreCase(hdr.getTaxType());
        String ppn = hasTax
            ? accDet.resolveAccountCode(hdr.getTenantId(), hdr.getCompanyId(), "AP_INVOICE", "PPN_MASUKAN")
            : null;

        // Nilai hutang = DPP + PPN; GR/IR hanya DPP (barang diterima)
        BigDecimal tax = hasTax ? hdr.getTaxAmount() : BigDecimal.ZERO;
        BigDecimal apTotal = hdr.getTotalAmount().add(tax);

        var lines = new java.util.ArrayList<JournalService.JournalLine>();
        lines.add(new JournalService.JournalLine(grIr, hdr.getTotalAmount(), BigDecimal.ZERO, "GR/IR Clearing (penyelesaian)"));
        if (hasTax) {
            lines.add(new JournalService.JournalLine(ppn, tax, BigDecimal.ZERO, "PPN Masukan"));
        }
        lines.add(new JournalService.JournalLine(ap, BigDecimal.ZERO, apTotal, "Hutang Usaha"));

        journalService.createJournal(hdr.getTenantId(), hdr.getCompanyId(), hdr.getInvoiceDate(), "PURCHASE",
            "Auto-Journal Purchase Invoice " + hdr.getDocNo(), "PURCHASE_INVOICE", hdr.getId(), lines);

        hdr.setStatus("POSTED");
        invRepo.save(hdr);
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

        // Jurnal Pembalik (Reversal) — account determination AP_INVOICE_REVERSAL
        String revAp   = accDet.resolveAccountCode(hdr.getTenantId(), hdr.getCompanyId(), "AP_INVOICE_REVERSAL", "AP");
        String revGrIr = accDet.resolveAccountCode(hdr.getTenantId(), hdr.getCompanyId(), "AP_INVOICE_REVERSAL", "GR_IR_CLEARING");

        boolean hasTaxRev = hdr.getTaxAmount() != null
            && hdr.getTaxAmount().compareTo(BigDecimal.ZERO) > 0
            && hdr.getTaxType() != null && !"NO_TAX".equalsIgnoreCase(hdr.getTaxType());
        String revPpn = hasTaxRev
            ? accDet.resolveAccountCode(hdr.getTenantId(), hdr.getCompanyId(), "AP_INVOICE_REVERSAL", "PPN_MASUKAN")
            : null;
        BigDecimal taxRev = hasTaxRev ? hdr.getTaxAmount() : BigDecimal.ZERO;
        BigDecimal apTotalRev = hdr.getTotalAmount().add(taxRev);

        var revLines = new java.util.ArrayList<JournalService.JournalLine>();
        revLines.add(new JournalService.JournalLine(revAp, apTotalRev, BigDecimal.ZERO, "Hutang Usaha (Reversal)"));
        revLines.add(new JournalService.JournalLine(revGrIr, BigDecimal.ZERO, hdr.getTotalAmount(), "GR/IR Clearing (Reversal)"));
        if (hasTaxRev) {
            revLines.add(new JournalService.JournalLine(revPpn, BigDecimal.ZERO, taxRev, "PPN Masukan (Reversal)"));
        }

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
            String vAp   = accDet.resolveAccountCode(hdr.getTenantId(), hdr.getCompanyId(), "AP_INVOICE_VOID", "AP");
            String vGrIr = accDet.resolveAccountCode(hdr.getTenantId(), hdr.getCompanyId(), "AP_INVOICE_VOID", "GR_IR_CLEARING");

            boolean hasTaxV = hdr.getTaxAmount() != null
                && hdr.getTaxAmount().compareTo(BigDecimal.ZERO) > 0
                && hdr.getTaxType() != null && !"NO_TAX".equalsIgnoreCase(hdr.getTaxType());
            String vPpn = hasTaxV
                ? accDet.resolveAccountCode(hdr.getTenantId(), hdr.getCompanyId(), "AP_INVOICE_VOID", "PPN_MASUKAN")
                : null;
            BigDecimal taxV = hasTaxV ? hdr.getTaxAmount() : BigDecimal.ZERO;
            BigDecimal apTotalV = hdr.getTotalAmount().add(taxV);

            var vLines = new java.util.ArrayList<JournalService.JournalLine>();
            vLines.add(new JournalService.JournalLine(vAp, apTotalV, BigDecimal.ZERO, "Hutang Usaha (Void)"));
            vLines.add(new JournalService.JournalLine(vGrIr, BigDecimal.ZERO, hdr.getTotalAmount(), "GR/IR Clearing (Void)"));
            if (hasTaxV) {
                vLines.add(new JournalService.JournalLine(vPpn, BigDecimal.ZERO, taxV, "PPN Masukan (Void)"));
            }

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