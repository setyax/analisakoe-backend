package id.analisakoe.sal.service;

import id.analisakoe.context.ContextService;
import org.springframework.beans.factory.annotation.Autowired;

import id.analisakoe.common.BusinessException;
import id.analisakoe.core.service.NumberRangeService;
import id.analisakoe.fin.service.JournalService;
import id.analisakoe.inv.dto.InventoryDtos.TransactionLine;
import id.analisakoe.inv.dto.InventoryDtos.TransactionRequest;
import id.analisakoe.inv.service.InventoryService;
import id.analisakoe.sal.entity.SalesReturnDtl;
import id.analisakoe.sal.entity.SalesReturnHdr;
import id.analisakoe.sal.repository.SalesReturnRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

@Service
public class SalesReturnService {

    @Autowired
    private ContextService context;
    @Autowired
    private NumberRangeService numberRangeService;
    private final SalesReturnRepository repo;
    private final InventoryService invService;
    private final JournalService journalService;

    public SalesReturnService(SalesReturnRepository repo, InventoryService invService, JournalService journalService) {
        this.repo = repo; this.invService = invService; this.journalService = journalService;
    }

    private SalesReturnHdr owned(Long id) {
        return repo.findByIdAndTenantIdAndCompanyId(id, context.tenantId(), context.companyId())
            .orElseThrow(() -> new BusinessException("Retur tidak ditemukan pada company aktif."));
    }

    @Transactional
    public void create(LocalDate date, Long customerId, Long invoiceId, Long warehouseId, String remarks, List<LineReq> lines) {
        if(lines == null || lines.isEmpty()) throw new BusinessException("Minimal 1 item diretur");

        SalesReturnHdr hdr = new SalesReturnHdr();
        hdr.setTenantId(context.tenantId()); hdr.setCompanyId(context.companyId());
        hdr.setDocNo(numberRangeService.generate("SALES_RETURN", "SR", date,
            context.tenantId(), context.companyId()));
        hdr.setDocDate(date); hdr.setCustomerId(customerId); hdr.setSalesInvoiceId(invoiceId);
        hdr.setWarehouseId(warehouseId); hdr.setRemarks(remarks); hdr.setStatus("DRAFT");

        BigDecimal total = BigDecimal.ZERO;
        BigDecimal tax = BigDecimal.ZERO;

        for(var l : lines) {
            if (l.qty() == null || l.qty().compareTo(BigDecimal.ZERO) <= 0)
                throw new BusinessException("Qty retur harus lebih dari nol.");
            if (l.price() == null || l.price().signum() < 0)
                throw new BusinessException("Harga retur tidak boleh negatif.");
            SalesReturnDtl d = new SalesReturnDtl();
            d.setItemId(l.itemId()); d.setUomId(l.uomId());
            d.setQty(l.qty()); d.setPrice(l.price());
            BigDecimal lineTotal = l.qty().multiply(l.price());
            d.setTotal(lineTotal);
            hdr.addDetail(d);

            total = total.add(lineTotal);
            tax = tax.add(lineTotal.multiply(new BigDecimal("0.11"))); // Asumsi PPN 11%
        }

        hdr.setTotalAmount(total.add(tax));
        hdr.setTaxAmount(tax);
        repo.save(hdr);
    }

    @Transactional
    public void post(Long id) {
        SalesReturnHdr hdr = owned(id);
        if (!"DRAFT".equals(hdr.getStatus())) throw new BusinessException("Hanya Retur DRAFT yang bisa diposting.");

        // 1. Tambah Stok ke Inventory (Mutasi IN)
        List<TransactionLine> invLines = new ArrayList<>();
        for (SalesReturnDtl d : hdr.getDetails()) {
            invLines.add(new TransactionLine(d.getItemId(), d.getUomId(), d.getQty()));
        }
        invService.createTransaction(new TransactionRequest("IN", hdr.getDocDate(), hdr.getWarehouseId(), "Retur Penjualan " + hdr.getDocNo(), invLines));

        // 2. Jurnal Retur Penjualan
        // Debit: Retur Penjualan (4102) sebesar DPP
        // Debit: Hutang PPN (2201) sebesar Pajak
        // Kredit: Piutang Usaha (1201) sebesar Total
        BigDecimal dpp = hdr.getTotalAmount().subtract(hdr.getTaxAmount());
        List<JournalService.JournalLine> lines = new ArrayList<>();
        if (dpp.signum() > 0)
            lines.add(new JournalService.JournalLine("4102", dpp, BigDecimal.ZERO, "Retur Penjualan"));
        if (hdr.getTaxAmount() != null && hdr.getTaxAmount().signum() > 0)
            lines.add(new JournalService.JournalLine("2201", hdr.getTaxAmount(), BigDecimal.ZERO, "Pengurangan PPN"));
        lines.add(new JournalService.JournalLine("1201", BigDecimal.ZERO, hdr.getTotalAmount(), "Pengurangan Piutang"));
        journalService.createJournal(hdr.getTenantId(), hdr.getCompanyId(), hdr.getDocDate(), "SALES_RETURN",
            "Retur Penjualan " + hdr.getDocNo(), lines);

        hdr.setStatus("POSTED");
        repo.save(hdr);
    }

    /** Unpost: tarik stok kembali dan buat jurnal pembalik. */
    @Transactional
    public void unpost(Long id) {
        SalesReturnHdr hdr = owned(id);
        if (!"POSTED".equals(hdr.getStatus()))
            throw new BusinessException("Hanya Retur POSTED yang bisa di-unpost.");

        List<TransactionLine> invLines = new ArrayList<>();
        for (SalesReturnDtl d : hdr.getDetails()) {
            invLines.add(new TransactionLine(d.getItemId(), d.getUomId(), d.getQty()));
        }
        invService.createTransaction(new TransactionRequest("OUT", hdr.getDocDate(), hdr.getWarehouseId(),
            "Unpost Retur Penjualan " + hdr.getDocNo(), invLines));

        BigDecimal dpp = hdr.getTotalAmount().subtract(hdr.getTaxAmount());
        List<JournalService.JournalLine> lines = new ArrayList<>();
        lines.add(new JournalService.JournalLine("1201", hdr.getTotalAmount(), BigDecimal.ZERO, "Piutang Usaha (Reversal Retur)"));
        if (dpp.signum() > 0)
            lines.add(new JournalService.JournalLine("4102", BigDecimal.ZERO, dpp, "Retur Penjualan (Reversal)"));
        if (hdr.getTaxAmount() != null && hdr.getTaxAmount().signum() > 0)
            lines.add(new JournalService.JournalLine("2201", BigDecimal.ZERO, hdr.getTaxAmount(), "PPN (Reversal Retur)"));
        journalService.createJournal(hdr.getTenantId(), hdr.getCompanyId(), hdr.getDocDate(), "SALES_RETURN_REVERSE",
            "Unpost Retur Penjualan " + hdr.getDocNo(), lines);

        hdr.setStatus("DRAFT");
        repo.save(hdr);
    }

    public record LineReq(Long itemId, Long uomId, BigDecimal qty, BigDecimal price) {}
}