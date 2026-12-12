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

    @org.springframework.beans.factory.annotation.Value("${app.ai.base-url:https://api.openai.com/v1}")
    private String aiBaseUrl;

    @org.springframework.beans.factory.annotation.Value("${app.ai.api-key:}")
    private String apiKey;

    @org.springframework.beans.factory.annotation.Value("${app.ai.model:gpt-4o-mini}")
    private String aiModel;

    private final org.springframework.web.client.RestTemplate restTemplate;

    public AnomalyDetectionService(ContextService context,
                                   org.springframework.boot.web.client.RestTemplateBuilder restTemplateBuilder) {
        this.context = context;
        this.restTemplate = restTemplateBuilder.build();
    }

    public record Finding(String severity, String module, String docType, Object docId,
                          String docNo, String message, String link) {}

    public record Section(String code, String title, String severity, String description,
                          List<Finding> findings) {}

    @Transactional(readOnly = true)
    public List<Section> detectAll() {
        Long tenantId = context.tenantId();
        Long companyId = context.companyId();
        java.util.Set<String> resolved = resolvedKeys(tenantId, companyId);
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
        // Sembunyikan temuan yang sudah diselesaikan (RESOLVED/FALSE_POSITIVE)
        if (!resolved.isEmpty()) {
            for (Section s : sections) {
                s.findings().removeIf(f -> resolved.contains(resKey(s.code(), f.docType(), f.docId())));
            }
        }
        sections.removeIf(s -> s.findings().isEmpty());
        return sections;
    }

    /** Kunci resolusi: rule_code|doc_type|doc_id, konsisten dengan fin.anomaly_resolution. */
    private static String resKey(String ruleCode, String docType, Object docId) {
        return ruleCode + "|" + docType + "|" + String.valueOf(docId);
    }

    /** Kumpulan kunci temuan yang sudah diselesaikan milik tenant/company aktif. */
    private java.util.Set<String> resolvedKeys(Long tenantId, Long companyId) {
        List<?> rows = em.createNativeQuery(
                "SELECT rule_code, doc_type, doc_id FROM fin.anomaly_resolution " +
                "WHERE tenant_id = :tenantId AND company_id = :compId")
            .setParameter("tenantId", tenantId).setParameter("compId", companyId)
            .getResultList();
        java.util.Set<String> keys = new java.util.HashSet<>();
        for (Object r : rows) {
            Object[] a = (Object[]) r;
            keys.add(a[0] + "|" + a[1] + "|" + String.valueOf(a[2]));
        }
        return keys;
    }

    /** Tandai temuan sebagai RESOLVED / FALSE_POSITIVE (idempoten via upsert). */
    @Transactional
    public void resolveFinding(Long tenantId, Long companyId, Long userId,
                               String ruleCode, String docType, Long docId,
                               String docNo, String status, String note) {
        if (!"RESOLVED".equals(status) && !"FALSE_POSITIVE".equals(status))
            throw new IllegalArgumentException("Status resolusi tidak valid: " + status);
        em.createNativeQuery(
                "INSERT INTO fin.anomaly_resolution " +
                "(tenant_id, company_id, rule_code, doc_type, doc_id, doc_no, status, resolution_note, resolved_by, resolved_at) " +
                "VALUES (:tenantId, :compId, :ruleCode, :docType, :docId, :docNo, :status, :note, :userId, now()) " +
                "ON CONFLICT (tenant_id, company_id, rule_code, doc_type, doc_id) DO UPDATE SET " +
                "doc_no = EXCLUDED.doc_no, status = EXCLUDED.status, " +
                "resolution_note = EXCLUDED.resolution_note, resolved_by = EXCLUDED.resolved_by, " +
                "resolved_at = now()")
            .setParameter("tenantId", tenantId).setParameter("compId", companyId)
            .setParameter("ruleCode", ruleCode).setParameter("docType", docType)
            .setParameter("docId", docId).setParameter("docNo", docNo)
            .setParameter("status", status).setParameter("note", note)
            .setParameter("userId", userId)
            .executeUpdate();
    }

    /** Riwayat resolusi milik tenant/company aktif (untuk panel Resolved). */
    @Transactional(readOnly = true)
    public List<Object[]> listResolved(Long tenantId, Long companyId) {
        return em.createNativeQuery(
                "SELECT r.rule_code, r.doc_type, r.doc_id, r.doc_no, r.status, " +
                "       r.resolution_note, r.resolved_at::text " +
                "FROM fin.anomaly_resolution r " +
                "WHERE r.tenant_id = :tenantId AND r.company_id = :compId " +
                "ORDER BY r.resolved_at DESC")
            .setParameter("tenantId", tenantId).setParameter("compId", companyId)
            .getResultList();
    }

    public record GuideResult(String guide, String source) {}

    /**
     * Panduan perbaikan temuan: pakai LLM bila API key dikonfigurasi
     * (app.ai.api-key di application.yml, endpoint OpenAI-compatible),
     * jika tidak / gagal -> fallback rule-based SAP/PSAK.
     */
    public GuideResult buildGuide(String ruleCode, String docType, String docNo, String message) {
        String prompt =
            "Anda adalah konsultan audit SAP/ERP. Temuan anomali berikut terdeteksi di sistem ERP: " +
            "\nRule: " + ruleCode + "\nTipe dokumen: " + docType +
            "\nNo. dokumen: " + docNo + "\nDetail: " + message +
            "\nBerikan panduan perbaikan langkah demi langkah (maks 8 langkah, bahasa Indonesia, " +
            "rujukan praktik SAP Audit Management / PSAK bila relevan).";

        String ai = tryLlmGuide(prompt);
        if (ai != null) return new GuideResult(ai, "AI");
        return new GuideResult(ruleBasedGuide(ruleCode, message), "RULE_BASED");
    }

    /** Panggil LLM bila app.ai.api-key tersedia; null bila tidak/gagal. */
    private String tryLlmGuide(String prompt) {
        if (apiKey == null || apiKey.isBlank()) return null;
        try {
            var headers = new org.springframework.http.HttpHeaders();
            headers.setContentType(org.springframework.http.MediaType.APPLICATION_JSON);
            headers.setBearerAuth(apiKey);
            String body = "{\"model\":\"" + aiModel + "\",\"messages\":[" +
                "{\"role\":\"system\",\"content\":\"Anda auditor internal SAP yang ringkas dan praktis.\"}," +
                "{\"role\":\"user\",\"content\":\"" + prompt.replace("\\", "\\\\").replace("\"", "\\\\\"").replace("\\n", "\\\\n") + "\"}]}";
            var resp = restTemplate.postForEntity(aiBaseUrl + "/chat/completions",
                new org.springframework.http.HttpEntity<>(body, headers), String.class);
            com.fasterxml.jackson.databind.JsonNode node =
                new com.fasterxml.jackson.databind.ObjectMapper().readTree(resp.getBody());
            String text = node.path("choices").path(0).path("message").path("content").asText("");
            return text.isBlank() ? null : text.trim();
        } catch (Exception e) {
            return null; // fallback rule-based
        }
    }

    /** Panduan statis per aturan (SAP/PSAK) — tetap jalan tanpa LLM. */
    private static String ruleBasedGuide(String ruleCode, String message) {
        return switch (ruleCode == null ? "" : ruleCode) {
            case "AP_POSTED_NO_JOURNAL", "AR_POSTED_NO_JOURNAL" ->
                "Dokumen POSTED tanpa jurnal melanggar prinsip audit trail SAP (dokumen = jurnal).\n" +
                "1. Buka dokumen terkait via tombol Buka dan catat nilai/statusnya.\n" +
                "2. Cek fin.journal_hdr: apakah jurnal ada tapi tidak ter-posting, atau sama sekali tidak dibuat.\n" +
                "3. Jika jurnal DRAFT: posting manual melalui Batch Posting (finance/batch-posting).\n" +
                "4. Jika jurnal tidak ada: buat jurnal penyesuaian manual sesuai mapping akun (Account Determination) yang benar.\n" +
                "5. Jika dokumen salah posting: lakukan unpost/reversal (jangan edit dokumen POSTED — immutability).\n" +
                "6. Setelah jurnal seimbang ter-posting, tandai temuan ini RESOLVED.";
            case "DOC_POSTED_NO_JOURNAL" ->
                "GRN/AP Invoice POSTED wajib menghasilkan jurnal otomatis (OBYC) ke buku besar.\n" +
                "1. Buka dokumen dan verifikasi status serta nilai.\n" +
                "2. Cek apakah mapping Account Determination (OBYC) untuk event ini sudah ada — kalau belum, generate/isi di menu Account Determination.\n" +
                "3. Posting ulang/confirm ulang dokumen bila sistem mendukung re-post, atau buat jurnal manual sesuai event (GRN: Dr Persediaan / Cr GR-IR; AP Invoice: Dr GR-IR + PPN Masukan / Cr Hutang).\n" +
                "4. Pastikan periode akuntansi dokumen terbuka (Fiscal Period Control).\n" +
                "5. Tandai RESOLVED setelah jurnal POSTED terverifikasi di General Journal.";
            case "DUPLICATE_VENDOR_INVOICE" ->
                "Potensi double posting hutang — kontrol SAP: invoice doublé dicegah via cek no. faktur supplier unik.\n" +
                "1. Bandingkan kedua dokumen: no. faktur supplier, tanggal, nilai, dan lampiran fisik.\n" +
                "2. Jika benar duplikat: void/batalkan salah satu invoice DRAFT, atau buat reversal bila sudah POSTED.\n" +
                "3. Jika bukan duplikat (mis. cicilan), beri catatan penjelasan lalu tandai FALSE_POSITIVE.\n" +
                "4. Pertimbangkan kontrol preventif: validasi keunikan supplier_invoice_no saat input.";
            case "STOCK_BALANCE_ANOMALY" ->
                "Saldo stok negatif / nilai yatim menandakan urutan transaksi atau kalkulasi biaya bermasalah (PSAK 14 — Persediaan).\n" +
                "1. Telusuri riwayat mutasi item di Inventory > Transactions untuk melihat transaksi penyebab.\n" +
                "2. Qty negatif: posting GRN/retur yang terlewat, atau penjualan/issue sebelum penerimaan — perbaiki urutan dokumen.\n" +
                "3. Qty 0 tapi nilai sisa: jalankan Recalculate Cost (inventory/recalculate) agar average cost dikalkulasi ulang.\n" +
                "4. Bila diperlukan penyesuaian, gunakan Stock Adjustment dengan jurnal INV_ADJ (Dr/Cr Persediaan vs Gain/Loss).\n" +
                "5. Tandai RESOLVED setelah saldo kembali konsisten.";
            case "PI_HEADER_DETAIL_MISMATCH", "SI_HEADER_DETAIL_MISMATCH", "PO_LINE_MISMATCH" ->
                "Total header ≠ jumlah detail melanggar integritas dokumen SAP.\n" +
                "1. Buka dokumen dan bandingkan header vs detail baris per baris.\n" +
                "2. Dokumen masih DRAFT: koreksi langsung barisnya lalu simpan ulang.\n" +
                "3. Dokumen POSTED: tidak boleh di-UPDATE — buat dokumen pembalik (reversal/return) lalu dokumen baru yang benar.\n" +
                "4. Verifikasi ulang pemeriksaan ini setelah koreksi, lalu tandai RESOLVED.";
            case "GRN_NO_PO_DETAIL", "DO_SO_STATUS_MISMATCH" ->
                "Integritas rantai dokumen (PO→GRN→Invoice, SO→DO) wajib sesuai SAP three-way match.\n" +
                "1. Buka dokumen dan periksa referensi dokumen sumbernya.\n" +
                "2. Pastikan dokumen sumber berstatus valid (bukan VOID/CANCELLED) dan qty tersedia.\n" +
                "3. Koreksi referensi pada dokumen DRAFT; untuk POSTED gunakan mekanisme void/reversal resmi.\n" +
                "4. Tandai RESOLVED atau FALSE_POSITIVE sesuai hasil verifikasi.";
            case "JOURNAL_UNBALANCED" ->
                "Jurnal posting tidak seimbang melanggar prinsip double-entry (Dr = Cr).\n" +
                "1. Buka jurnal di General Journal dan catat selisihnya.\n" +
                "2. Cek baris jurnal: debit vs kredit, kurs, dan pembulatan.\n" +
                "3. Koreksi via jurnal penyesuaian (bukan edit jurnal POSTED — immutability).\n" +
                "4. Tandai RESOLVED setelah jurnal koreksi ter-posting seimbang.";
            default ->
                "Panduan umum tindak lanjut temuan audit:\n" +
                "1. Buka dokumen terkait via tombol Buka dan verifikasi status serta nilainya.\n" +
                "2. Rujuk praktik SAP: dokumen POSTED tidak boleh diubah — gunakan reversal/return.\n" +
                "3. Buat jurnal koreksi bila terdapat selisih pembukuan, sesuai Account Determination (OBYC).\n" +
                "4. Setelah terverifikasi konsisten, tandai temuan ini RESOLVED (atau FALSE_POSITIVE bila temuan keliru).\n\n" +
                "Detail temuan: " + (message == null ? "-" : message);
        };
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
     * AP Invoice -> jurnal PURCHASE / AP_INVOICE dengan ref_type/ref_id atau remarks.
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
            "           AND j.journal_type IN ('PURCHASE','AP_INVOICE') AND j.status='POSTED' " +
            "           AND ((j.ref_type IN ('PURCHASE_INVOICE','AP_INVOICE') AND j.ref_id=h.id) OR j.remarks LIKE '%'||h.doc_no||'%')) as jcount " +
            "FROM pur.purchase_invoice_hdr h " +
            "WHERE h.tenant_id=:tenantId AND h.company_id=:compId AND h.status='POSTED' " +
            "  AND (SELECT count(*) FROM fin.journal_hdr j " +
            "        WHERE j.tenant_id=h.tenant_id AND j.company_id=h.company_id " +
            "          AND j.journal_type IN ('PURCHASE','AP_INVOICE') AND j.status='POSTED' " +
            "          AND ((j.ref_type IN ('PURCHASE_INVOICE','AP_INVOICE') AND j.ref_id=h.id) OR j.remarks LIKE '%'||h.doc_no||'%')) = 0 " +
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
