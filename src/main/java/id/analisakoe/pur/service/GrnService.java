package id.analisakoe.pur.service;

import id.analisakoe.common.BusinessException;
import id.analisakoe.context.ContextService;
import id.analisakoe.inv.service.InventoryService;
import id.analisakoe.core.service.NumberRangeService;
import id.analisakoe.pur.entity.GrnDtl;
import id.analisakoe.pur.entity.GrnHdr;
import id.analisakoe.pur.entity.PurchaseOrderHdr;
import id.analisakoe.pur.repository.GrnRepository;
import id.analisakoe.pur.repository.PurchaseOrderRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class GrnService {
    @Autowired
    private ContextService context;
    private final GrnRepository grnRepo;
    private final PurchaseOrderRepository poRepo;
    private final NumberRangeService numberRangeService;
    private final id.analisakoe.fin.service.FiscalPeriodGuardService fiscalPeriodGuard;

    public GrnService(GrnRepository grnRepo, PurchaseOrderRepository poRepo, NumberRangeService numberRangeService, id.analisakoe.fin.service.FiscalPeriodGuardService fiscalPeriodGuard) {
        this.numberRangeService = numberRangeService;
        this.fiscalPeriodGuard = fiscalPeriodGuard;
        this.grnRepo = grnRepo; this.poRepo = poRepo;
    }

    private GrnHdr ownedGrn(Long id) {
        return grnRepo.findByIdAndTenantIdAndCompanyId(id, context.tenantId(), context.companyId())
            .orElseThrow(() -> new BusinessException("GRN tidak ditemukan pada company aktif."));
    }

    private PurchaseOrderHdr ownedPo(Long id) {
        return poRepo.findByIdAndTenantIdAndCompanyId(id, context.tenantId(), context.companyId())
            .orElseThrow(() -> new BusinessException("PO tidak ditemukan pada company aktif."));
    }

    /**
     * PO dianggap lunas bila setiap line-nya sudah diterima >= qty PO,
     * menghitung semua GRN non-VOID (termasuk DRAFT) untuk PO tersebut.
     * Konsisten dengan perhitungan sisa di UiGrnController /api/po-details.
     */
    private boolean isPoFullyReceived(Long poId) {
        PurchaseOrderHdr po = poRepo.findById(poId).orElse(null);
        if (po == null) return false;
        Map<Long, BigDecimal> received = new HashMap<>();
        for (GrnHdr g : grnRepo.findByPoId(poId)) {
            if ("VOID".equals(g.getStatus())) continue;
            for (GrnDtl d : g.getDetails()) {
                received.merge(d.getItemId(),
                    d.getQtyReceived() != null ? d.getQtyReceived() : BigDecimal.ZERO,
                    BigDecimal::add);
            }
        }
        for (var d : po.getDetails()) {
            BigDecimal r = received.getOrDefault(d.getItemId(), BigDecimal.ZERO);
            if (d.getQty() == null || r.compareTo(d.getQty()) < 0) return false;
        }
        return !po.getDetails().isEmpty();
    }

    @Transactional
    public void createGrn(Long poId, LocalDate date, String remarks, List<LineReq> lines) {
        PurchaseOrderHdr po = ownedPo(poId);
			
		validateQtyAgainstPo(po, null, lines);	

        GrnHdr hdr = new GrnHdr();
        hdr.setTenantId(po.getTenantId()); hdr.setCompanyId(po.getCompanyId());
        hdr.setDocNo(numberRangeService.generate("GRN", "GRN", date, po.getTenantId(), po.getCompanyId()));
        hdr.setDocDate(date); hdr.setPoId(poId); hdr.setRemarks(remarks);
        hdr.setStatus("DRAFT");

        for (var l : lines) {
            if (l.qtyReceived() == null || l.qtyReceived().compareTo(BigDecimal.ZERO) <= 0)
                throw new BusinessException("Qty terima harus lebih dari nol untuk item " + l.itemId());
            GrnDtl d = new GrnDtl();
            d.setItemId(l.itemId()); d.setUomId(l.uomId()); d.setQtyReceived(l.qtyReceived());
            if (l.batchNo() != null && !l.batchNo().isBlank()) {
                d.setBatchNo(l.batchNo().trim());
                d.setExpiredDate(l.expiredDate());
            }
            hdr.addDetail(d);
        }
		
		// ===== V28: Guard Direct PO =====
if (hdr.getPoId() != null) {
    var poCheck = ownedPo(hdr.getPoId());

    if (!"CONFIRMED".equals(poCheck.getStatus())) {
        throw new IllegalStateException(
            "GRN hanya bisa dibuat untuk PO berstatus CONFIRMED. " +
            "Status saat ini: " + poCheck.getStatus());
    }

    if (poCheck.getPoType() == id.analisakoe.pur.entity.PurchaseOrderHdr.PoType.DIRECT
            && poCheck.getBypassReason() != null
            && poCheck.getBypassApprovedBy() == null) {
        throw new IllegalStateException(
            "Direct PO ini memiliki bypass yang belum disetujui manager. " +
            "GRN tidak bisa dibuat sampai bypass disetujui.");
    }
}
        grnRepo.save(hdr);
    }

    @Transactional
    public void confirmGrn(Long id) {
        GrnHdr hdr = ownedGrn(id);
        if (!"DRAFT".equals(hdr.getStatus())) throw new BusinessException("Hanya GRN berstatus DRAFT yang bisa di-Confirm.");
		
		// BARU: validasi final sebelum stok bertambah
        if (hdr.getPoId() != null) {
            PurchaseOrderHdr po = poRepo.findByIdAndTenantIdAndCompanyId(
                hdr.getPoId(), hdr.getTenantId(), hdr.getCompanyId()).orElse(null);
            if (po != null) {
                List<LineReq> current = new ArrayList<>();
                for (var d : hdr.getDetails()) {
                    current.add(new LineReq(d.getItemId(), d.getUomId(),
                        d.getQtyReceived() != null ? d.getQtyReceived() : BigDecimal.ZERO,
                        d.getBatchNo(), d.getExpiredDate()));
                }
                validateQtyAgainstPo(po, id, current);
            }
        }

        fiscalPeriodGuard.assertOpen(hdr.getTenantId(), hdr.getCompanyId(), hdr.getDocDate(), "GRN", hdr.getDocNo());

        // 1. Update Status PO menjadi RECEIVED hanya jika seluruh line PO
        //    sudah diterima penuh; penerimaan parsial tetap CONFIRMED agar
        //    sisa qty masih bisa diterima lewat GRN berikutnya.
        PurchaseOrderHdr po = poRepo.findById(hdr.getPoId()).orElse(null);
        if (po != null) {
            po.setStatus(isPoFullyReceived(po.getId()) ? "RECEIVED" : "CONFIRMED");
            poRepo.save(po);
        }

        // 2. Update Status GRN
        hdr.setStatus("CONFIRMED");
        grnRepo.save(hdr);
    }

    @Transactional
    public void unconfirmGrn(Long id) {
        GrnHdr hdr = ownedGrn(id);

        if (!"CONFIRMED".equals(hdr.getStatus())) {
            throw new BusinessException(
                "Hanya GRN berstatus CONFIRMED yang bisa di-Unconfirm."
            );
        }

        // Tanggal kontrol mengikuti tanggal dokumen reversal yang digunakan
        // oleh Stock Movement dan Journal pada controller.
        fiscalPeriodGuard.assertOpen(
            hdr.getTenantId(),
            hdr.getCompanyId(),
            hdr.getDocDate(),
            "GRN UNCONFIRM",
            hdr.getDocNo()
        );

        // Jangan membuat Inventory OUT di sini.
        // StockValuationService pada controller sudah melakukan satu kali OUT.

        // Tandai DRAFT lebih dulu agar GRN ini tidak ikut terhitung
        // dalam pengecekan lunas di bawah.
        hdr.setStatus("DRAFT");
        grnRepo.save(hdr);

        PurchaseOrderHdr po = poRepo.findById(hdr.getPoId()).orElse(null);
        if (po != null) {
            // Setelah reversal, PO kembali CONFIRMED kecuali masih lunas
            // diterima oleh GRN CONFIRMED lain.
            po.setStatus(isPoFullyReceived(po.getId()) ? "RECEIVED" : "CONFIRMED");
            poRepo.save(po);
        }
    }

    @Transactional
    public void voidGrn(Long id) {
        GrnHdr hdr = ownedGrn(id);
        if ("CONFIRMED".equals(hdr.getStatus())) {
            throw new BusinessException("GRN sudah CONFIRMED. Lakukan Unconfirm terlebih dahulu sebelum Void.");
        }
        hdr.setStatus("VOID");
        grnRepo.save(hdr);
    }
	
	        @Transactional
    public void updateQty(Long grnId, List<LineQty> lines) {
        GrnHdr hdr = ownedGrn(grnId);
        if (!"DRAFT".equals(hdr.getStatus())) {
            throw new BusinessException("Hanya GRN berstatus DRAFT yang bisa diubah.");
        }
        if (hdr.getPoId() == null) {
            throw new BusinessException("GRN tidak punya referensi PO ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â tidak bisa divalidasi.");
        }

        // Map detailId -> qty baru
        Map<Long, BigDecimal> newQty = new HashMap<>();
        for (LineQty l : lines) {
            if (l.qty() != null && l.qty().compareTo(BigDecimal.ZERO) > 0) {
                newQty.put(l.detailId(), l.qty());
            }
        }

        // Bangun "proposed state" = detail lama + qty baru
        List<LineReq> proposed = new ArrayList<>();
        for (var d : hdr.getDetails()) {
            BigDecimal q = newQty.getOrDefault(d.getId(), d.getQtyReceived());
            proposed.add(new LineReq(d.getItemId(), d.getUomId(),
                q != null ? q : BigDecimal.ZERO, d.getBatchNo(), d.getExpiredDate()));
        }

        // Validasi terhadap PO
        PurchaseOrderHdr po = ownedPo(hdr.getPoId());
        validateQtyAgainstPo(po, grnId, proposed);

        // Apply
        for (var d : hdr.getDetails()) {
            BigDecimal q = newQty.get(d.getId());
            if (q != null) d.setQtyReceived(q);
        }
        grnRepo.save(hdr);
    }
	
	    /**
     * Validasi: total qty yang akan diterima untuk tiap item
     * (dari GRN ini + SEMUA GRN lain non-VOID untuk PO yang sama,
     * TERMASUK GRN yang masih DRAFT) <= qty PO item tersebut.
     *
     * GRN DRAFT ikut dihitung karena dia "menahan" sisa qty PO:
     * kalau di-skip, beberapa GRN DRAFT bisa saling menumpuk
     * hingga total penerimaan melebihi qty PO.
     *
     * @param po            header PO
     * @param excludeGrnId  id GRN yang SEDANG diedit (agar tidak dobel-hitung). null untuk GRN baru.
     * @param proposedLines line yang akan disimpan (itemId + qtyReceived)
     */
    private void validateQtyAgainstPo(PurchaseOrderHdr po, Long excludeGrnId, List<LineReq> proposedLines) {
        // 1. Qty PO per item
        Map<Long, BigDecimal> poQty = new HashMap<>();
        for (var pod : po.getDetails()) {
            BigDecimal q = pod.getQty() != null ? pod.getQty() : BigDecimal.ZERO;
            poQty.merge(pod.getItemId(), q, BigDecimal::add);
        }

        // 2. Qty dari GRN lain (non-VOID, selain GRN yang sedang diedit)
        Map<Long, BigDecimal> otherQty = new HashMap<>();
        for (GrnHdr other : grnRepo.findByTenantIdAndCompanyIdAndPoId(
                po.getTenantId(), po.getCompanyId(), po.getId())) {
            if (excludeGrnId != null && excludeGrnId.equals(other.getId())) continue;
            if ("VOID".equals(other.getStatus())) continue;
            for (var d : other.getDetails()) {
                if (d.getQtyReceived() != null) {
                    otherQty.merge(d.getItemId(), d.getQtyReceived(), BigDecimal::add);
                }
            }
        }

        // 3. Qty dari line yang akan disimpan
        Map<Long, BigDecimal> thisQty = new HashMap<>();
        for (var l : proposedLines) {
            if (l.qtyReceived() != null && l.qtyReceived().compareTo(BigDecimal.ZERO) > 0) {
                thisQty.merge(l.itemId(), l.qtyReceived(), BigDecimal::add);
            }
        }

        // 4. Validasi
        for (var e : thisQty.entrySet()) {
            Long itemId = e.getKey();
            BigDecimal t = e.getValue();
            BigDecimal o = otherQty.getOrDefault(itemId, BigDecimal.ZERO);
            BigDecimal p = poQty.getOrDefault(itemId, BigDecimal.ZERO);
            if (t.add(o).compareTo(p) > 0) {
                throw new BusinessException(
                    "Qty item #" + itemId + " melebihi PO. " +
                    "PO=" + p.toPlainString() +
                    ", sudah diterima/ditahan GRN lain=" + o.toPlainString() +
                    ", GRN ini=" + t.toPlainString() +
                    ", sisa boleh diterima=" + p.subtract(o).max(BigDecimal.ZERO).toPlainString()
                );
            }
        }
    }

	
    public record LineQty(Long detailId, BigDecimal qty) {}

	
    public record LineReq(Long itemId, Long uomId, BigDecimal qtyReceived,
                          String batchNo, LocalDate expiredDate) {}
}