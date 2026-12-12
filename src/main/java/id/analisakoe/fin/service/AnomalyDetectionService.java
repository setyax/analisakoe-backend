package id.analisakoe.fin.service;

import id.analisakoe.context.ContextService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

/**
 * Read-only detector for data/posting anomalies. No mutations.
 * All queries are scoped by tenant/company from ContextService.
 */
@Service
public class AnomalyDetectionService {

    @PersistenceContext
    private EntityManager em;

    private final ContextService context;

    public AnomalyDetectionService(ContextService context) {
        this.context = context;
    }

    public record Finding(String severity, String module, String docType, Object docId,
                          String docNo, String message, String link) {}

    public record Section(String code, String title, String severity, String description,
                          List<Finding> findings) {}

    @Transactional(readOnly = true)
    public List<Section> detectAll() {
        Long tenantId = context.tenantId();
        Long companyId = context.companyId();
        List<Section> sections = new ArrayList<>();
        sections.add(apPostedWithoutJournal(tenantId, companyId));
        sections.add(arPostedWithoutJournal(tenantId, companyId));
        sections.add(unbalancedPostedJournals(tenantId, companyId));
        sections.add(poLineAmountMismatch(tenantId, companyId));
        sections.add(grnWithoutPoDetail(tenantId, companyId));
        sections.add(deliveryOrderSoStatusMismatch(tenantId, companyId));
        sections.add(salesInvoiceMismatch(tenantId, companyId));
        sections.add(purchaseInvoiceMismatch(tenantId, companyId));
        sections.add(grnAndApInvoiceWithoutJournal(tenantId, companyId));
        sections.add(duplicateVendorInvoices(tenantId, companyId));
        sections.add(negativeOrOrphanStockBalance(tenantId, companyId));
        return sections;
    }

    private Section apPostedWithoutJournal(Long tenantId, Long companyId) {
        String sql = "SELECT ap.id, ap.doc_no, ap.doc_date::text, ap.amount::text, " +
            " (SELECT count(*) FROM fin.journal_hdr j WHERE j.tenant_id=ap.tenant_id AND j.company_id=ap.company_id " +
            "    AND j.journal_type='AP_PAY' AND j.status='POSTED' AND j.remarks LIKE '%'||ap.doc_no||'%') as jcount, " +
            " (SELECT count(*) FROM fin.cash_bank_trx c WHERE c.tenant_id=ap.tenant_id AND c.company_id=ap.company_id " +
            "    AND c.status='POSTED' AND c.remarks LIKE '%'||ap.doc_no||'%') as ccount " +
            "FROM fin.ap_payment ap " +
            "WHERE ap.tenant_id=:tenantId AND ap.company_id=:compId AND ap.status='POSTED' " +
            "AND ((SELECT count(*) FROM fin.journal_hdr j WHERE j.tenant_id=ap.tenant_id AND j.company_id=ap.company_id " +
            "      AND j.journal_type='AP_PAY' AND j.status='POSTED' AND j.remarks LIKE '%'||ap.doc_no||'%') = 0 " +
            "  OR (SELECT count(*) FROM fin.cash_bank_trx c WHERE c.tenant_id=ap.tenant_id AND c.company_id=ap.company_id " +
            "      AND c.status='POSTED' AND c.remarks LIKE '%'||ap.doc_no||'%') = 0) " +
            "ORDER BY ap.id DESC";
        List<Object[]> rows = em.createNativeQuery(sql)
            .setParameter("tenantId", tenantId).setParameter("compId", companyId).getResultList();
        List<Finding> findings = new ArrayList<>();
        for (Object[] r : rows) {
            long j = ((Number) r[4]).longValue();
            long c = ((Number) r[5]).longValue();
            findings.add(new Finding("CRITICAL", "FIN", "AP_PAYMENT", r[0], str(r[1]),
                "AP POSTED amount=" + str(r[3]) + " tanggal " + str(r[2]) + " tapi jurnal AP_PAY=" + j + ", cash/bank=" + c + ".",
                "/ui/finance/ap-payments"));
        }
        return new Section("AP_POSTED_NO_POSTING", "AP Payment POSTED tanpa jurnal/kas", "CRITICAL",
            "Pembayaran hutang berstatus POSTED harus punya jurnal AP_PAY dan transaksi kas/bank.", findings);
    }

    private Section arPostedWithoutJournal(Long tenantId, Long companyId) {
        String sql = "SELECT ar.id, ar.doc_no, ar.doc_date::text, ar.amount::text, " +
            " (SELECT count(*) FROM fin.journal_hdr j WHERE j.tenant_id=ar.tenant_id AND j.company_id=ar.company_id " +
            "    AND j.journal_type='AR_COLLECT' AND j.status='POSTED' AND j.remarks LIKE '%'||ar.doc_no||'%') as jcount, " +
            " (SELECT count(*) FROM fin.cash_bank_trx c WHERE c.tenant_id=ar.tenant_id AND c.company_id=ar.company_id " +
            "    AND c.status='POSTED' AND c.remarks LIKE '%'||ar.doc_no||'%') as ccount " +
            "FROM fin.ar_collection ar " +
            "WHERE ar.tenant_id=:tenantId AND ar.company_id=:compId AND ar.status='POSTED' " +
            "AND ((SELECT count(*) FROM fin.journal_hdr j WHERE j.tenant_id=ar.tenant_id AND j.company_id=ar.company_id " +
            "      AND j.journal_type='AR_COLLECT' AND j.status='POSTED' AND j.remarks LIKE '%'||ar.doc_no||'%') = 0 " +
            "  OR (SELECT count(*) FROM fin.cash_bank_trx c WHERE c.tenant_id=ar.tenant_id AND c.company_id=ar.company_id " +
            "      AND c.status='POSTED' AND c.remarks LIKE '%'||ar.doc_no||'%') = 0) " +
            "ORDER BY ar.id DESC";
        List<Object[]> rows = em.createNativeQuery(sql)
            .setParameter("tenantId", tenantId).setParameter("compId", companyId).getResultList();
        List<Finding> findings = new ArrayList<>();
        for (Object[] r : rows) {
            long j = ((Number) r[4]).longValue();
            long c = ((Number) r[5]).longValue();
            findings.add(new Finding("CRITICAL", "FIN", "AR_COLLECTION", r[0], str(r[1]),
                "AR POSTED amount=" + str(r[3]) + " tanggal " + str(r[2]) + " tapi jurnal AR_COLLECT=" + j + ", cash/bank=" + c + ".",
                "/ui/finance/receipts"));
        }
        return new Section("AR_POSTED_NO_POSTING", "AR Receipt POSTED tanpa jurnal/kas", "CRITICAL",
            "Penerimaan piutang berstatus POSTED harus punya jurnal AR_COLLECT dan transaksi kas/bank.", findings);
    }

    private Section unbalancedPostedJournals(Long tenantId, Long companyId) {
        String sql = "SELECT h.id, h.doc_no, h.doc_date::text, h.journal_type, " +
            "COALESCE(SUM(d.debit),0)::text, COALESCE(SUM(d.credit),0)::text, COUNT(d.id)::text, " +
            "(COALESCE(SUM(d.debit),0)-COALESCE(SUM(d.credit),0))::text " +
            "FROM fin.journal_hdr h LEFT JOIN fin.journal_dtl d ON d.header_id=h.id " +
            "WHERE h.tenant_id=:tenantId AND h.company_id=:compId AND h.status='POSTED' " +
            "GROUP BY h.id,h.doc_no,h.doc_date,h.journal_type " +
            "HAVING ABS(COALESCE(SUM(d.debit),0)-COALESCE(SUM(d.credit),0)) > 0.01 OR COUNT(d.id)=0 " +
            "ORDER BY h.id DESC";
        List<Object[]> rows = em.createNativeQuery(sql)
            .setParameter("tenantId", tenantId).setParameter("compId", companyId).getResultList();
        List<Finding> findings = new ArrayList<>();
        for (Object[] r : rows) {
            findings.add(new Finding("CRITICAL", "FIN", "JOURNAL", r[0], str(r[1]),
                "Jurnal POSTED " + str(r[3]) + " tanggal " + str(r[2]) + " debit=" + str(r[4]) + " credit=" + str(r[5])
                    + " lines=" + str(r[6]) + " selisih=" + str(r[7]) + ".",
                "/ui/finance/journals/" + r[0] + "/view"));
        }
        return new Section("JOURNAL_UNBALANCED", "Jurnal POSTED tidak balance/kosong", "CRITICAL",
            "Jurnal POSTED harus punya detail dan total debit = total credit.", findings);
    }

    private Section poLineAmountMismatch(Long tenantId, Long companyId) {
        String sql = "SELECT h.id, h.doc_no, h.status, d.id, d.item_id::text, " +
            "COALESCE(d.qty,0)::text, COALESCE(d.price,0)::text, COALESCE(d.subtotal,0)::text, " +
            "COALESCE(d.dpp,0)::text, COALESCE(d.tax_amount,0)::text, COALESCE(d.line_total,0)::text " +
            "FROM pur.purchase_order_dtl d " +
            "JOIN pur.purchase_order_hdr h ON h.id=d.header_id " +
            "WHERE h.tenant_id=:tenantId AND h.company_id=:compId " +
            "AND COALESCE(h.status,'') NOT IN ('VOID','CANCELLED') " +
            "AND ( (ABS(COALESCE(d.line_total,0)) < 0.01 AND ABS(COALESCE(d.qty,0)*COALESCE(d.price,0)) > 0.01) " +
            "   OR (ABS(COALESCE(d.line_total,0)) >= 0.01 " +
            "       AND ABS(COALESCE(d.line_total,0) - (COALESCE(d.dpp, COALESCE(d.qty,0)*COALESCE(d.price,0)) + COALESCE(d.tax_amount,0))) > 0.01) ) " +
            "ORDER BY h.id DESC, d.id DESC";
        List<Object[]> rows = em.createNativeQuery(sql)
            .setParameter("tenantId", tenantId).setParameter("compId", companyId).getResultList();
        List<Finding> findings = new ArrayList<>();
        for (Object[] r : rows) {
            findings.add(new Finding("HIGH", "PUR", "PURCHASE_ORDER", r[0], str(r[1]),
                "PO line #" + str(r[3]) + " (item " + str(r[4]) + ") qty=" + str(r[5]) + " price=" + str(r[6])
                    + " subtotal=" + str(r[7]) + " dpp=" + str(r[8]) + " tax=" + str(r[9]) + " line_total=" + str(r[10]) + ".",
                "/ui/purchasing/po/" + r[0] + "/view"));
        }
        return new Section("PO_LINE_AMOUNT_MISMATCH", "PO detail line_total/dpp/tax tidak konsisten", "HIGH",
            "Baris PO harus memiliki line_total/dpp/tax yang konsisten dengan qty x harga. Nilai 0 pada line_total menyebabkan laporan/3-way match salah.", findings);
    }

    private Section grnWithoutPoDetail(Long tenantId, Long companyId) {
        String sql = "SELECT g.id, g.doc_no, g.doc_date::text, g.po_id::text, g.status, d.id, d.item_id::text, COALESCE(d.qty_received,0)::text " +
            "FROM pur.grn_dtl d JOIN pur.grn_hdr g ON g.id=d.header_id " +
            "WHERE g.tenant_id=:tenantId AND g.company_id=:compId AND g.po_id IS NOT NULL AND d.po_detail_id IS NULL " +
            "AND COALESCE(g.status,'') NOT IN ('VOID','CANCELLED') " +
            "ORDER BY g.id DESC, d.id DESC";
        List<Object[]> rows = em.createNativeQuery(sql)
            .setParameter("tenantId", tenantId).setParameter("compId", companyId).getResultList();
        List<Finding> findings = new ArrayList<>();
        for (Object[] r : rows) {
            findings.add(new Finding("MEDIUM", "PUR", "GRN", r[0], str(r[1]),
                "GRN " + str(r[1]) + " (PO " + str(r[3]) + ") line #" + str(r[5]) + " item=" + str(r[6])
                    + " qty=" + str(r[7]) + " tidak punya po_detail_id.",
                "/ui/purchasing/grn/" + r[0] + "/view"));
        }
        return new Section("GRN_NO_PO_DETAIL", "GRN detail tanpa referensi baris PO", "MEDIUM",
            "GRN dari PO seharusnya menyimpan po_detail_id agar 3-way match bisa per baris.", findings);
    }

    private Section deliveryOrderSoStatusMismatch(Long tenantId, Long companyId) {
        String sql = "SELECT d.id, d.doc_no, d.doc_date::text, d.status, d.so_id::text, s.doc_no, s.status " +
            "FROM sal.delivery_order_hdr d JOIN sal.sales_order_hdr s ON s.id=d.so_id " +
            "WHERE d.tenant_id=:tenantId AND d.company_id=:compId " +
            "AND d.status NOT IN ('VOID','CANCELLED') " +
            "AND s.status NOT IN ('CONFIRMED','DELIVERED','CLOSED','COMPLETED') " +
            "ORDER BY d.id DESC";
        List<Object[]> rows = em.createNativeQuery(sql)
            .setParameter("tenantId", tenantId).setParameter("compId", companyId).getResultList();
        List<Finding> findings = new ArrayList<>();
        for (Object[] r : rows) {
            findings.add(new Finding("MEDIUM", "SAL", "DELIVERY_ORDER", r[0], str(r[1]),
                "DO " + str(r[1]) + " status " + str(r[3]) + " menunjuk SO " + str(r[5]) + " yang berstatus " + str(r[6]) + ".",
                "/ui/sales/delivery-orders/" + r[0] + "/view"));
        }
        return new Section("DO_SO_STATUS_MISMATCH", "DO aktif untuk SO yang belum siap", "MEDIUM",
            "Delivery Order aktif seharusnya hanya menunjuk SO berstatus CONFIRMED/DELIVERED/CLOSED.", findings);
    }

    private Section salesInvoiceMismatch(Long tenantId, Long companyId) {
        String sql = "SELECT h.id, h.doc_no, h.status, COALESCE(h.total_amount,0)::text, " +
            "COALESCE(SUM(d.dpp),0)::text, COALESCE(SUM(d.ppn_amount),0)::text, COUNT(d.id)::text " +
            "FROM sal.sales_invoice_hdr h LEFT JOIN sal.sales_invoice_dtl d ON d.header_id=h.id " +
            "WHERE h.tenant_id=:tenantId AND h.company_id=:compId " +
            "AND COALESCE(h.status,'') NOT IN ('VOID','CANCELLED') " +
            "GROUP BY h.id,h.doc_no,h.status,h.total_amount " +
            "HAVING ABS(COALESCE(h.total_amount,0) - (COALESCE(SUM(d.dpp),0)+COALESCE(SUM(d.ppn_amount),0))) > 0.01 " +
            "ORDER BY h.id DESC";
        List<Object[]> rows = em.createNativeQuery(sql)
            .setParameter("tenantId", tenantId).setParameter("compId", companyId).getResultList();
        List<Finding> findings = new ArrayList<>();
        for (Object[] r : rows) {
            findings.add(new Finding("HIGH", "SAL", "SALES_INVOICE", r[0], str(r[1]),
                "Invoice " + str(r[1]) + " total=" + str(r[3]) + " tapi sum(dpp)+sum(ppn)=" + str(r[4]) + "+" + str(r[5]) + " (lines=" + str(r[6]) + ").",
                "/ui/sales/invoices/" + r[0] + "/edit"));
        }
        return new Section("SI_HEADER_DETAIL_MISMATCH", "Sales Invoice header vs detail tidak cocok", "HIGH",
            "Total header invoice harus sama dengan jumlah DPP+PPN detail.", findings);
    }

    private Section purchaseInvoiceMismatch(Long tenantId, Long companyId) {
        String sql = "SELECT h.id, h.doc_no, h.status, COALESCE(h.total_amount,0)::text, COALESCE(SUM(d.total),0)::text, COUNT(d.id)::text " +
            "FROM pur.purchase_invoice_hdr h LEFT JOIN pur.purchase_invoice_dtl d ON d.header_id=h.id " +
            "WHERE h.tenant_id=:tenantId AND h.company_id=:compId " +
            "AND COALESCE(h.status,'') NOT IN ('VOID','CANCELLED') " +
            "GROUP BY h.id,h.doc_no,h.status,h.total_amount " +
            "HAVING ABS(COALESCE(h.total_amount,0) - COALESCE(SUM(d.total),0)) > 0.01 " +
            "ORDER BY h.id DESC";
        List<Object[]> rows = em.createNativeQuery(sql)
            .setParameter("tenantId", tenantId).setParameter("compId", companyId).getResultList();
        List<Finding> findings = new ArrayList<>();
        for (Object[] r : rows) {
            findings.add(new Finding("HIGH", "PUR", "PURCHASE_INVOICE", r[0], str(r[1]),
                "PI " + str(r[1]) + " total=" + str(r[3]) + " tapi sum(detail.total)=" + str(r[4]) + " (lines=" + str(r[5]) + ").",
                "/ui/purchasing/invoices/" + r[0] + "/view"));
        }
        return new Section("PI_HEADER_DETAIL_MISMATCH", "Purchase Invoice header vs detail tidak cocok", "HIGH",
            "Total header purchase invoice harus sama dengan jumlah total detail.", findings);
    }

    /**
     * CRITICAL: dokumen GRN (CONFIRMED/POSTED) dan AP Invoice (POSTED)
     * yang belum memiliki jurnal terkait di fin.journal_hdr.
     * GRN -> jurnal MM GRN dengan ref_type/ref_id atau remarks mengandung doc_no.
     * AP Invoice -> jurnal MM AP_INVOICE dengan ref_type/ref_id atau remarks.
     */
    private Section grnAndApInvoiceWithoutJournal(Long tenantId, Long companyId) {
        List<Finding> findings = new ArrayList<>();

        String grnSql =
            "SELECT g.id, g.doc_no, g.doc_date::text, g.status, " +
            "       (SELECT count(*) FROM fin.journal_hdr j " +
            "         WHERE j.tenant_id=g.tenant_id AND j.company_id=g.company_id " +
            "           AND j.journal_type='GRN' AND j.status='POSTED' " +
            "           AND ((j.ref_type='GRN' AND j.ref_id=g.id) OR j.remarks LIKE '%'||g.doc_no||'%')) as jcount " +
            "FROM pur.grn_hdr g " +
            "WHERE g.tenant_id=:tenantId AND g.company_id=:compId " +
            "  AND g.status IN ('CONFIRMED','POSTED') " +
            "  AND (SELECT count(*) FROM fin.journal_hdr j " +
            "        WHERE j.tenant_id=g.tenant_id AND j.company_id=g.company_id " +
            "          AND j.journal_type='GRN' AND j.status='POSTED' " +
            "          AND ((j.ref_type='GRN' AND j.ref_id=g.id) OR j.remarks LIKE '%'||g.doc_no||'%')) = 0 " +
            "ORDER BY g.id DESC";
        List<Object[]> rows = em.createNativeQuery(grnSql)
            .setParameter("tenantId", tenantId).setParameter("compId", companyId).getResultList();
        for (Object[] r : rows) {
            findings.add(new Finding("CRITICAL", "MM", "GRN", r[0], str(r[1]),
                "GRN " + str(r[1]) + " tanggal " + str(r[2]) + " status " + str(r[3])
                    + " belum memiliki jurnal GRN (persediaan/GR-IR) — nilai stok & GR-IR tidak tercatat di buku besar.",
                "/ui/purchasing/grn/" + r[0] + "/view"));
        }

        String apSql =
            "SELECT h.id, h.doc_no, h.invoice_date::text, h.total_amount::text, " +
            "       (SELECT count(*) FROM fin.journal_hdr j " +
            "         WHERE j.tenant_id=h.tenant_id AND j.company_id=h.company_id " +
            "           AND j.journal_type='AP_INVOICE' AND j.status='POSTED' " +
            "           AND ((j.ref_type='AP_INVOICE' AND j.ref_id=h.id) OR j.remarks LIKE '%'||h.doc_no||'%')) as jcount " +
            "FROM pur.purchase_invoice_hdr h " +
            "WHERE h.tenant_id=:tenantId AND h.company_id=:compId AND h.status='POSTED' " +
            "  AND (SELECT count(*) FROM fin.journal_hdr j " +
            "        WHERE j.tenant_id=h.tenant_id AND j.company_id=h.company_id " +
            "          AND j.journal_type='AP_INVOICE' AND j.status='POSTED' " +
            "          AND ((j.ref_type='AP_INVOICE' AND j.ref_id=h.id) OR j.remarks LIKE '%'||h.doc_no||'%')) = 0 " +
            "ORDER BY h.id DESC";
        rows = em.createNativeQuery(apSql)
            .setParameter("tenantId", tenantId).setParameter("compId", companyId).getResultList();
        for (Object[] r : rows) {
            findings.add(new Finding("CRITICAL", "FI", "AP_INVOICE", r[0], str(r[1]),
                "AP Invoice " + str(r[1]) + " tanggal " + str(r[2]) + " POSTED amount=" + str(r[3])
                    + " belum memiliki jurnal AP_INVOICE (GR-IR/hutang) — hutang usaha tidak tercatat di buku besar.",
                "/ui/purchasing/invoices/" + r[0] + "/view"));
        }

        return new Section("DOC_POSTED_NO_JOURNAL", "GRN / AP Invoice POSTED tanpa jurnal", "CRITICAL",
            "Dokumen GRN CONFIRMED/POSTED dan AP Invoice POSTED wajib menghasilkan jurnal posting otomatis (OBYC) ke buku besar.", findings);
    }

    /**
     * HIGH: potensi tagihan ganda (double invoice) — purchase_invoice_hdr
     * aktif (DRAFT/POSTED, tanpa VOID/CANCELLED) dengan supplier_id +
     * total_amount identik dalam selisih tanggal <= 7 hari.
     */
    private Section duplicateVendorInvoices(Long tenantId, Long companyId) {
        String sql =
            "SELECT a.id, a.doc_no, a.supplier_invoice_no, a.invoice_date::text, a.total_amount::text, s.name, b.id, b.doc_no, b.invoice_date::text " +
            "FROM pur.purchase_invoice_hdr a " +
            "JOIN pur.purchase_invoice_hdr b " +
            "  ON b.tenant_id=a.tenant_id AND b.company_id=a.company_id " +
            " AND b.id > a.id " +
            " AND b.supplier_id = a.supplier_id " +
            " AND ABS(b.total_amount - a.total_amount) < 0.01 " +
            " AND ABS(b.invoice_date - a.invoice_date) <= 7 " +
            " AND b.status NOT IN ('VOID','CANCELLED') " +
            "LEFT JOIN md.supplier s ON s.tenant_id=a.tenant_id AND s.company_id=a.company_id AND s.id=a.supplier_id " +
            "WHERE a.tenant_id=:tenantId AND a.company_id=:compId " +
            "  AND a.status NOT IN ('VOID','CANCELLED') " +
            "ORDER BY a.supplier_id, a.invoice_date, a.id";
        List<Object[]> rows = em.createNativeQuery(sql)
            .setParameter("tenantId", tenantId).setParameter("compId", companyId).getResultList();
        List<Finding> findings = new ArrayList<>();
        for (Object[] r : rows) {
            findings.add(new Finding("HIGH", "PUR", "AP_INVOICE", r[0], str(r[1]),
                "Tagihan ganda terdeteksi: " + str(r[1]) + " (no. faktur supplier " + str(r[2]) + ", tgl " + str(r[3])
                    + ", amount=" + str(r[4]) + ", supplier " + str(r[5]) + ") mirip dengan " + str(r[7])
                    + " (tgl " + str(r[8]) + ") — selisih tanggal <= 7 hari, supplier & total identik.",
                "/ui/purchasing/invoices/" + r[0] + "/view"));
        }
        return new Section("DUPLICATE_VENDOR_INVOICE", "Potensi tagihan ganda supplier", "HIGH",
            "Purchase invoice aktif dengan supplier dan total identik dalam rentang <= 7 hari berpotensi double posting hutang.", findings);
    }

    /**
     * HIGH: anomali saldo stok — qty < 0, atau qty = 0 tapi total_value <> 0.
     * inv.stock_balance tidak punya company_id: isolasi company dilakukan
     * lewat join md.warehouse (tenant_id AND company_id).
     */
    private Section negativeOrOrphanStockBalance(Long tenantId, Long companyId) {
        String sql =
            "SELECT sb.id, sb.item_id::text, i.code, i.name, w.code, w.name, " +
            "       sb.qty::text, sb.total_value::text, sb.avg_cost::text " +
            "FROM inv.stock_balance sb " +
            "JOIN md.warehouse w ON w.tenant_id=sb.tenant_id AND w.id=sb.warehouse_id " +
            "LEFT JOIN md.item i ON i.tenant_id=sb.tenant_id AND i.id=sb.item_id " +
            "WHERE sb.tenant_id=:tenantId AND w.company_id=:compId " +
            "  AND (sb.qty < 0 OR (sb.qty = 0 AND sb.total_value <> 0)) " +
            "ORDER BY sb.id DESC";
        List<Object[]> rows = em.createNativeQuery(sql)
            .setParameter("tenantId", tenantId).setParameter("compId", companyId).getResultList();
        List<Finding> findings = new ArrayList<>();
        for (Object[] r : rows) {
            findings.add(new Finding("HIGH", "INV", "STOCK_BALANCE", r[0], str(r[2]),
                "Saldo stok item " + str(r[2]) + " (" + str(r[3]) + ") di warehouse " + str(r[4]) + " (" + str(r[5]) + "):"
                    + " qty=" + str(r[6]) + ", total_value=" + str(r[7]) + ", avg_cost=" + str(r[8])
                    + " — qty negatif atau qty 0 tapi nilai sisa.",
                "/ui/inventory/stock-balance"));
        }
        return new Section("STOCK_BALANCE_ANOMALY", "Saldo stok negatif / nilai yatim", "HIGH",
            "Saldo stok tidak boleh qty negatif, dan qty 0 harus berarti nilai 0 — keduanya menandakan transaksi stok/kalkulasi biaya yang bermasalah.", findings);
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }
}
