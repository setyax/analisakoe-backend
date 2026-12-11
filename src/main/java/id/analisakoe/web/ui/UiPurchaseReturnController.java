package id.analisakoe.web.ui;

import id.analisakoe.common.BusinessException;
import id.analisakoe.context.ContextService;
import id.analisakoe.core.menu.MenuService;
import id.analisakoe.fin.service.AccountDeterminationService;
import id.analisakoe.fin.service.JournalService;
import id.analisakoe.inv.dto.InventoryDtos.TransactionLine;
import id.analisakoe.inv.dto.InventoryDtos.TransactionRequest;
import id.analisakoe.inv.service.InventoryService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.servlet.http.HttpSession;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Controller
@RequestMapping("/ui/purchasing/returns")
public class UiPurchaseReturnController {

    @PersistenceContext
    private EntityManager em;

    private static final String STOCK_REMARK_POST = "Retur Pembelian ";
    private static final String STOCK_REMARK_UNPOST = "Unpost Retur Pembelian ";

    private final MenuService menuService;
    private final JournalService journalService;
    private final AccountDeterminationService accDet;
    private final InventoryService inventoryService;
    private final ContextService context;

    public UiPurchaseReturnController(MenuService menuService, JournalService journalService,
                                      InventoryService inventoryService, ContextService context,
                                      AccountDeterminationService accDet) {
        this.menuService = menuService;
        this.journalService = journalService;
        this.inventoryService = inventoryService;
        this.context = context;
        this.accDet = accDet;
    }

    // ============================================================
    // LIST
    // ============================================================
    @GetMapping
    public String list(HttpSession session, Model model) {
        SessionUser user = (SessionUser) session.getAttribute(SessionInterceptor.SESSION_USER);
        Long compId = context.companyId();

        model.addAttribute("user", user);
        model.addAttribute("pageTitle", "Purchase Returns");
        model.addAttribute("menus", menuService.buildTreeForUser(user.getPermissions()));

        String sql = "SELECT h.id, h.doc_no, h.doc_date, COALESCE(s.name, '-') AS supplier_name, " +
                     "h.total_amount, COALESCE(h.status, 'DRAFT') " +
                     "FROM pur.purchase_return_hdr h " +
                     "LEFT JOIN md.supplier s ON h.supplier_id = s.id " +
                     "WHERE h.company_id = :compId " +
                     "ORDER BY h.id DESC";
        List<Object[]> returns = em.createNativeQuery(sql)
                .setParameter("compId", compId)
                .getResultList();
        model.addAttribute("returns", returns);

        return "ui/purchasing/purchase_return_list";
    }

    // ============================================================
    // FORM TAMBAH
    // ============================================================
    @GetMapping("/new")
    public String newForm(HttpSession session, Model model) {
        SessionUser user = (SessionUser) session.getAttribute(SessionInterceptor.SESSION_USER);
        model.addAttribute("user", user);
        model.addAttribute("pageTitle", "New Purchase Return");
        model.addAttribute("menus", menuService.buildTreeForUser(user.getPermissions()));
        model.addAttribute("today", LocalDate.now());
        model.addAttribute("isNew", true);
        model.addAttribute("nextDocNo", generateDocNo(context.companyId()));

        // 1. Supplier
        List<Object[]> suppliers = em.createNativeQuery(
                "SELECT id, name FROM md.supplier " +
                "WHERE tenant_id = :tenantId AND company_id = :companyId AND deleted_at IS NULL ORDER BY name")
                .setParameter("tenantId", context.tenantId())
                .setParameter("companyId", context.companyId())
                .getResultList();
        model.addAttribute("suppliers", suppliers);

        // 2. Item
        List<Object[]> items = em.createNativeQuery(
                "SELECT id, code, name FROM md.item " +
                "WHERE tenant_id = :tenantId AND company_id = :companyId AND deleted_at IS NULL ORDER BY name")
                .setParameter("tenantId", context.tenantId())
                .setParameter("companyId", context.companyId())
                .getResultList();
        model.addAttribute("items", items);

        // 3. UOM (tenant-level)
        List<Object[]> uoms = em.createNativeQuery(
                "SELECT id, code, name FROM md.uom WHERE tenant_id = :tenantId ORDER BY code")
                .setParameter("tenantId", context.tenantId())
                .getResultList();
        model.addAttribute("uoms", uoms);

        // 4. Price List + UOM dari price list
        addPriceMaps(model);

        return "ui/purchasing/purchase_return_form";
    }

    // ============================================================
    // SIMPAN
    // ============================================================
        @Transactional
    @PostMapping
    public String save(@RequestParam LocalDate docDate,
                       @RequestParam Long supplierId,
                       @RequestParam String docNo,
                       @RequestParam(required = false) String remarks,
                       @RequestParam("itemIds") List<Long> itemIds,
                       @RequestParam("qtys") List<BigDecimal> qtys,
                       @RequestParam("prices") List<BigDecimal> prices,
                       @RequestParam(value = "uomIds", required = false) List<Long> uomIds,
                       HttpSession session,
                       RedirectAttributes ra) {
        SessionUser user = (SessionUser) session.getAttribute(SessionInterceptor.SESSION_USER);
        Long compId = context.companyId();

        // 1. Validasi & hitung total
        if (itemIds == null || itemIds.isEmpty()) {
            ra.addFlashAttribute("error", "Minimal harus ada 1 item yang diretur.");
            return "redirect:/ui/purchasing/returns/new";
        }

        BigDecimal totalAmount = BigDecimal.ZERO;
        for (int i = 0; i < itemIds.size(); i++) {
            if (itemIds.get(i) == null) continue;
            BigDecimal qty = qtys.get(i);
            BigDecimal price = prices.get(i);
            if (qty == null || price == null) continue;
            if (qty.compareTo(BigDecimal.ZERO) <= 0) continue;
            totalAmount = totalAmount.add(qty.multiply(price));
        }
        if (totalAmount.compareTo(BigDecimal.ZERO) <= 0) {
            ra.addFlashAttribute("error", "Total retur harus lebih dari 0.");
            return "redirect:/ui/purchasing/returns/new";
        }

        // 2. Insert Header
        Object newIdRaw = em.createNativeQuery(
            "INSERT INTO pur.purchase_return_hdr " +
            "(tenant_id, company_id, doc_no, doc_date, supplier_id, total_amount, remarks, status) " +
            "VALUES (:tenantId, :compId, :docNo, :docDate, :supplierId, :totalAmount, :remarks, 'DRAFT') " +
            "RETURNING id")
          .setParameter("tenantId", context.tenantId())
          .setParameter("compId", compId)
          .setParameter("docNo", docNo)
          .setParameter("docDate", docDate)
          .setParameter("supplierId", supplierId)
          .setParameter("totalAmount", totalAmount)
          .setParameter("remarks", remarks)
          .getSingleResult();
        Long headerId = ((Number) newIdRaw).longValue();

        // 3. Siapkan default UOM
        Long defaultUomId = null;
        try {
            Object defUom = em.createNativeQuery("SELECT id FROM md.uom LIMIT 1").getSingleResult();
            if (defUom != null) defaultUomId = ((Number) defUom).longValue();
        } catch (Exception ignored) {}

        // 4. Insert Detail — stok & jurnal baru dibuat saat POSTING
        for (int i = 0; i < itemIds.size(); i++) {
            Long itemId = itemIds.get(i);
            BigDecimal qty = qtys.get(i);
            BigDecimal price = prices.get(i);

            if (itemId == null || qty == null || price == null) continue;
            if (qty.compareTo(BigDecimal.ZERO) <= 0) continue;

            Long uomId = null;
            if (uomIds != null && i < uomIds.size() && uomIds.get(i) != null) {
                uomId = uomIds.get(i);
            } else {
                uomId = defaultUomId;
            }
            if (uomId == null) {
                throw new RuntimeException("Tidak ada data UOM. Silakan tambahkan UOM di Master Data.");
            }

            BigDecimal subtotal = qty.multiply(price);

            // Insert Detail
            em.createNativeQuery(
                "INSERT INTO pur.purchase_return_dtl " +
                "(header_id, item_id, uom_id, qty, price, total, subtotal) " +
                "VALUES (:hdrId, :itemId, :uomId, :qty, :price, :total, :subtotal)")
              .setParameter("hdrId", headerId)
              .setParameter("itemId", itemId)
              .setParameter("uomId", uomId)
              .setParameter("qty", qty)
              .setParameter("price", price)
              .setParameter("total", subtotal)
              .setParameter("subtotal", subtotal)
              .executeUpdate();
        }

        ra.addFlashAttribute("success", "Purchase Return " + docNo
                + " disimpan sebagai DRAFT. Klik Posting untuk mengurangi stok & membuat jurnal.");
        return "redirect:/ui/purchasing/returns";
    }

    // ============================================================
    // HAPUS
    // ============================================================
    @Transactional
    @PostMapping("/{id}/delete")
    public String delete(@PathVariable Long id, HttpSession session, RedirectAttributes ra) {
        try {
            SessionUser user = (SessionUser) session.getAttribute(SessionInterceptor.SESSION_USER);
            Long compId = context.companyId();

            // Cek status
            Object status = em.createNativeQuery(
                    "SELECT status FROM pur.purchase_return_hdr WHERE id = :id "
                    + "AND tenant_id = :tenantId AND company_id = :compId")
                    .setParameter("id", id).setParameter("tenantId", context.tenantId())
                    .setParameter("compId", compId).getSingleResult();
            if (!"DRAFT".equals(String.valueOf(status))) {
                throw new Exception("Hanya retur berstatus DRAFT yang bisa dihapus. " +
                    "Klik Unpost dulu untuk retur yang sudah POSTED.");
            }

            // Hapus detail dulu
            em.createNativeQuery(
                "DELETE FROM pur.purchase_return_dtl WHERE header_id = :id")
              .setParameter("id", id).executeUpdate();

            // Hapus header
            em.createNativeQuery(
                "DELETE FROM pur.purchase_return_hdr WHERE id = :id "
                + "AND tenant_id = :tenantId AND company_id = :compId")
              .setParameter("id", id).setParameter("tenantId", context.tenantId())
              .setParameter("compId", compId).executeUpdate();

            ra.addFlashAttribute("success", "Purchase Return berhasil dihapus.");
        } catch (Exception e) {
            ra.addFlashAttribute("error", "Gagal hapus: " + e.getMessage());
        }
        return "redirect:/ui/purchasing/returns";
    }
	
	    // ============================================================
    // EDIT FORM
    // ============================================================
    @GetMapping("/{id}/edit")
    public String editForm(@PathVariable Long id, HttpSession session, Model model, RedirectAttributes ra) {
        SessionUser user = (SessionUser) session.getAttribute(SessionInterceptor.SESSION_USER);
        Long compId = context.companyId();
        
        model.addAttribute("user", user);
        model.addAttribute("pageTitle", "Edit Purchase Return");
        model.addAttribute("menus", menuService.buildTreeForUser(user.getPermissions()));
        model.addAttribute("today", LocalDate.now());
        model.addAttribute("isNew", false);
        addPriceMaps(model);

        try {
            Object[] hdr = (Object[]) em.createNativeQuery(
                "SELECT id, doc_no, doc_date, supplier_id, total_amount, remarks, status, tenant_id, company_id " +
                "FROM pur.purchase_return_hdr WHERE id = :id AND company_id = :compId")
                .setParameter("id", id).setParameter("compId", compId).getSingleResult();
            
            if (!"DRAFT".equals(hdr[6])) {
                ra.addFlashAttribute("error", "Hanya dokumen DRAFT yang bisa diedit.");
                return "redirect:/ui/purchasing/returns";
            }

            Map<String, Object> header = new HashMap<>();
            header.put("id", hdr[0]);
            header.put("docNo", hdr[1]);
            header.put("docDate", hdr[2]);
            header.put("supplierId", hdr[3]);
            header.put("totalAmount", hdr[4]);
            header.put("remarks", hdr[5]);
            model.addAttribute("header", header);
            model.addAttribute("docDateValue", toLocalDate(hdr[2]).toString());

            // Detail
            List<Object[]> details = em.createNativeQuery(
                "SELECT item_id, uom_id, qty, price, subtotal FROM pur.purchase_return_dtl WHERE header_id = :id")
                .setParameter("id", id).getResultList();
            model.addAttribute("details", details);

            // Master data
            model.addAttribute("suppliers", em.createNativeQuery(
                "SELECT id, name FROM md.supplier WHERE tenant_id = :tenantId AND company_id = :compId " +
                "AND deleted_at IS NULL ORDER BY name")
                .setParameter("tenantId", context.tenantId())
                .setParameter("compId", context.companyId()).getResultList());
            model.addAttribute("items", em.createNativeQuery(
                "SELECT id, code, name FROM md.item WHERE tenant_id = :tenantId AND company_id = :compId " +
                "AND deleted_at IS NULL ORDER BY name")
                .setParameter("tenantId", context.tenantId())
                .setParameter("compId", context.companyId()).getResultList());
            model.addAttribute("uoms", em.createNativeQuery(
                "SELECT id, code, name FROM md.uom WHERE tenant_id = :tenantId ORDER BY code")
                .setParameter("tenantId", context.tenantId()).getResultList());
            model.addAttribute("nextDocNo", hdr[1]);

        } catch (Exception e) {
            ra.addFlashAttribute("error", "Retur tidak ditemukan: " + e.getMessage());
            return "redirect:/ui/purchasing/returns";
        }

        return "ui/purchasing/purchase_return_form";
    }

    // ============================================================
    // UPDATE (SIMPAN EDIT)
    // ============================================================
    @Transactional
    @PostMapping("/{id}")
    public String update(@PathVariable Long id,
                         @RequestParam LocalDate docDate,
                         @RequestParam Long supplierId,
                         @RequestParam String docNo,
                         @RequestParam(required = false) String remarks,
                         @RequestParam("itemIds") List<Long> itemIds,
                         @RequestParam("qtys") List<BigDecimal> qtys,
                         @RequestParam("prices") List<BigDecimal> prices,
                         @RequestParam(value = "uomIds", required = false) List<Long> uomIds,
                         HttpSession session,
                         RedirectAttributes ra) {
        SessionUser user = (SessionUser) session.getAttribute(SessionInterceptor.SESSION_USER);
        Long compId = context.companyId();

        try {
            Object currentStatus = em.createNativeQuery(
                    "SELECT status FROM pur.purchase_return_hdr WHERE id = :id "
                    + "AND tenant_id = :tenantId AND company_id = :compId")
                .setParameter("id", id).setParameter("tenantId", context.tenantId())
                .setParameter("compId", compId).getSingleResult();
            if (!"DRAFT".equals(String.valueOf(currentStatus)))
                throw new Exception("Hanya retur berstatus DRAFT yang bisa diubah.");
            if (itemIds.size() != qtys.size() || itemIds.size() != prices.size())
                throw new Exception("Jumlah item, qty, dan harga tidak cocok.");

            // Hitung total
            BigDecimal totalAmount = BigDecimal.ZERO;
            for (int i = 0; i < itemIds.size(); i++) {
                if (itemIds.get(i) == null) continue;
                if (qtys.get(i) == null || prices.get(i) == null) continue;
                if (qtys.get(i).compareTo(BigDecimal.ZERO) <= 0)
                    throw new Exception("Qty retur harus lebih dari nol.");
                if (prices.get(i).signum() < 0)
                    throw new Exception("Harga retur tidak boleh negatif.");
                totalAmount = totalAmount.add(qtys.get(i).multiply(prices.get(i)));
            }

            // Update header
            em.createNativeQuery(
                "UPDATE pur.purchase_return_hdr SET doc_date = :docDate, supplier_id = :supplierId, " +
                "total_amount = :totalAmount, remarks = :remarks WHERE id = :id "
                + "AND tenant_id = :tenantId AND company_id = :compId")
              .setParameter("docDate", docDate)
              .setParameter("supplierId", supplierId)
              .setParameter("totalAmount", totalAmount)
              .setParameter("remarks", remarks)
              .setParameter("id", id)
              .setParameter("tenantId", context.tenantId())
              .setParameter("compId", compId)
              .executeUpdate();

            // Hapus detail lama
            em.createNativeQuery("DELETE FROM pur.purchase_return_dtl WHERE header_id = :id")
              .setParameter("id", id).executeUpdate();

            // Insert detail baru
            Long defaultUomId = null;
            try {
                Object defUom = em.createNativeQuery("SELECT id FROM md.uom LIMIT 1").getSingleResult();
                if (defUom != null) defaultUomId = ((Number) defUom).longValue();
            } catch (Exception ignored) {}

            for (int i = 0; i < itemIds.size(); i++) {
                Long itemId = itemIds.get(i);
                BigDecimal qty = qtys.get(i);
                BigDecimal price = prices.get(i);
                if (itemId == null || qty == null || price == null) continue;
                if (qty.compareTo(BigDecimal.ZERO) <= 0) continue;

                Long uomId = (uomIds != null && i < uomIds.size() && uomIds.get(i) != null) 
                             ? uomIds.get(i) : defaultUomId;

                em.createNativeQuery(
                    "INSERT INTO pur.purchase_return_dtl (header_id, item_id, uom_id, qty, price, total, subtotal) " +
                    "VALUES (:hdrId, :itemId, :uomId, :qty, :price, :total, :subtotal)")
                  .setParameter("hdrId", id)
                  .setParameter("itemId", itemId)
                  .setParameter("uomId", uomId)
                  .setParameter("qty", qty)
                  .setParameter("price", price)
                  .setParameter("total", qty.multiply(price))
                  .setParameter("subtotal", qty.multiply(price))
                  .executeUpdate();
            }

            ra.addFlashAttribute("success", "Purchase Return berhasil diupdate.");
        } catch (Exception e) {
            ra.addFlashAttribute("error", "Gagal update: " + e.getMessage());
        }
        return "redirect:/ui/purchasing/returns";
    }

    // ============================================================
    // POSTING (DRAFT -> POSTED): stok keluar & jurnal otomatis
    // ============================================================
    @Transactional
    @PostMapping("/{id}/posting")
    public String posting(@PathVariable Long id, RedirectAttributes ra) {
        try {
            ReturnHeader hdr = loadReturnHeader(id);
            postDocument(id, hdr);
            ra.addFlashAttribute("success", "Purchase Return " + hdr.docNo()
                    + " berhasil diposting. Stok berkurang & hutang supplier dipotong.");
        } catch (Exception e) {
            ra.addFlashAttribute("error", "Gagal posting: " + e.getMessage());
        }
        return "redirect:/ui/purchasing/returns";
    }

    @Transactional
    @PostMapping("/{id}/unpost")
    public String unpost(@PathVariable Long id, RedirectAttributes ra) {
        try {
            ReturnHeader hdr = loadReturnHeader(id);
            unpostDocument(id, hdr);
            ra.addFlashAttribute("success", "Posting " + hdr.docNo()
                    + " dibatalkan (stok & jurnal dibalik). Dokumen kembali DRAFT.");
        } catch (Exception e) {
            ra.addFlashAttribute("error", "Gagal unpost: " + e.getMessage());
        }
        return "redirect:/ui/purchasing/returns";
    }

    private record ReturnHeader(Long id, String docNo, LocalDate docDate, BigDecimal total, String status) {}

    private ReturnHeader loadReturnHeader(Long id) {
        List<Object[]> rows = em.createNativeQuery(
                "SELECT id, doc_no, doc_date, total_amount, COALESCE(status, 'DRAFT') " +
                "FROM pur.purchase_return_hdr " +
                "WHERE id = :id AND tenant_id = :tenantId AND company_id = :compId")
                .setParameter("id", id)
                .setParameter("tenantId", context.tenantId())
                .setParameter("compId", context.companyId())
                .getResultList();
        if (rows.isEmpty()) throw new BusinessException("Dokumen retur tidak ditemukan pada company aktif.");
        Object[] r = rows.get(0);
        return new ReturnHeader(((Number) r[0]).longValue(), String.valueOf(r[1]),
                toLocalDate(r[2]), (BigDecimal) r[3], String.valueOf(r[4]));
    }

    private void postDocument(Long id, ReturnHeader hdr) {
        if (!"DRAFT".equals(hdr.status())) {
            throw new BusinessException("Hanya retur DRAFT yang bisa diposting. Status saat ini: " + hdr.status());
        }
        List<TransactionLine> lines = loadReturnLines(id);
        if (lines.isEmpty()) throw new BusinessException("Retur belum punya item.");

        Long whId = getDefaultWarehouse(context.companyId());
        if (whId == null) throw new BusinessException("Warehouse belum tersedia untuk company ini.");

        inventoryService.createTransaction(new TransactionRequest(
                "OUT", hdr.docDate(), whId, STOCK_REMARK_POST + hdr.docNo(), lines));

        journalService.createJournal(context.tenantId(), context.companyId(), hdr.docDate(),
                "PURCHASE_RETURN", "Retur Pembelian " + hdr.docNo(), "PURCHASE_RETURN", id,
                List.of(
                        new JournalService.JournalLine(
                            accDet.resolveAccountCode(context.tenantId(), context.companyId(), "PURCHASE_RETURN", "AP"),
                            hdr.total(), BigDecimal.ZERO, "Potong Hutang Supplier"),
                        new JournalService.JournalLine(
                            accDet.resolveAccountCode(context.tenantId(), context.companyId(), "PURCHASE_RETURN", "INVENTORY"),
                            BigDecimal.ZERO, hdr.total(), "Kurangi Persediaan")));

        setReturnStatus(id, "POSTED");
    }

    private void unpostDocument(Long id, ReturnHeader hdr) {
        if (!"POSTED".equals(hdr.status())) {
            throw new BusinessException("Hanya retur POSTED yang bisa di-unpost. Status saat ini: " + hdr.status());
        }

        // Stok hanya dibalik kalau saat posting memang tercatat mutasi OUT untuk dokumen ini.
        if (stockMovementCount(STOCK_REMARK_POST + hdr.docNo())
                > stockMovementCount(STOCK_REMARK_UNPOST + hdr.docNo())) {
            List<TransactionLine> lines = loadReturnLines(id);
            Long whId = getDefaultWarehouse(context.companyId());
            if (whId != null && !lines.isEmpty()) {
                inventoryService.createTransaction(new TransactionRequest(
                        "IN", hdr.docDate(), whId, STOCK_REMARK_UNPOST + hdr.docNo(), lines));
            }
        }

        // Jurnal pembalik hanya dibuat kalau jurnal retur memang pernah dibuat.
        if (journalCount("PURCHASE_RETURN", id) > journalCount("PURCHASE_RETURN_REVERSE", id)) {
            journalService.createJournal(context.tenantId(), context.companyId(), hdr.docDate(),
                    "PURCHASE_RETURN_REVERSE", "Unpost Retur Pembelian " + hdr.docNo(),
                    "PURCHASE_RETURN_REVERSE", id,
                    List.of(
                            new JournalService.JournalLine(
                                accDet.resolveAccountCode(context.tenantId(), context.companyId(), "PURCHASE_RETURN_REVERSAL", "INVENTORY"),
                                hdr.total(), BigDecimal.ZERO, "Persediaan (Reversal)"),
                            new JournalService.JournalLine(
                                accDet.resolveAccountCode(context.tenantId(), context.companyId(), "PURCHASE_RETURN_REVERSAL", "AP"),
                                BigDecimal.ZERO, hdr.total(), "Hutang Usaha (Reversal)")));
        }

        setReturnStatus(id, "DRAFT");
    }

    private List<TransactionLine> loadReturnLines(Long headerId) {
        List<Object[]> rows = em.createNativeQuery(
                "SELECT item_id, uom_id, qty FROM pur.purchase_return_dtl WHERE header_id = :id ORDER BY id")
                .setParameter("id", headerId)
                .getResultList();
        List<TransactionLine> lines = new ArrayList<>();
        for (Object[] r : rows) {
            lines.add(new TransactionLine(((Number) r[0]).longValue(),
                    r[1] == null ? null : ((Number) r[1]).longValue(), (BigDecimal) r[2]));
        }
        return lines;
    }

    private void setReturnStatus(Long id, String status) {
        em.createNativeQuery("UPDATE pur.purchase_return_hdr SET status = :status " +
                "WHERE id = :id AND tenant_id = :tenantId AND company_id = :compId")
                .setParameter("status", status)
                .setParameter("id", id)
                .setParameter("tenantId", context.tenantId())
                .setParameter("compId", context.companyId())
                .executeUpdate();
    }

    private long stockMovementCount(String remarks) {
        Object count = em.createNativeQuery(
                "SELECT COUNT(*) FROM inv.transaction_header " +
                "WHERE tenant_id = :tenantId AND company_id = :compId AND remarks = :remarks")
                .setParameter("tenantId", context.tenantId())
                .setParameter("compId", context.companyId())
                .setParameter("remarks", remarks)
                .getSingleResult();
        return ((Number) count).longValue();
    }

    private long journalCount(String refType, Long refId) {
        Object count = em.createNativeQuery(
                "SELECT COUNT(*) FROM fin.journal_hdr " +
                "WHERE tenant_id = :tenantId AND company_id = :compId AND ref_type = :refType AND ref_id = :refId")
                .setParameter("tenantId", context.tenantId())
                .setParameter("compId", context.companyId())
                .setParameter("refType", refType)
                .setParameter("refId", refId)
                .getSingleResult();
        return ((Number) count).longValue();
    }

    private static LocalDate toLocalDate(Object value) {
        if (value instanceof LocalDate ld) return ld;
        if (value instanceof java.sql.Date d) return d.toLocalDate();
        if (value instanceof java.util.Date d) {
            return d.toInstant().atZone(java.time.ZoneId.systemDefault()).toLocalDate();
        }
        return LocalDate.parse(String.valueOf(value));
    }

    // ============================================================
    // PRINT
    // ============================================================
    @GetMapping("/{id}/print")
    public String print(@PathVariable Long id, HttpSession session, Model model) {
        SessionUser user = (SessionUser) session.getAttribute(SessionInterceptor.SESSION_USER);
        Long compId = context.companyId();
        model.addAttribute("user", user);

        try {
            Object[] hdr = (Object[]) em.createNativeQuery(
                "SELECT h.id, h.doc_no, h.doc_date, h.total_amount, COALESCE(h.remarks,''), " +
                "COALESCE(s.name,'-'), COALESCE(c.name,'-') " +
                "FROM pur.purchase_return_hdr h " +
                "LEFT JOIN md.supplier s ON h.supplier_id = s.id " +
                "LEFT JOIN sys.company c ON h.company_id = c.id " +
                "WHERE h.id = :id AND h.company_id = :compId")
                .setParameter("id", id).setParameter("compId", compId).getSingleResult();

            Map<String, Object> header = new HashMap<>();
            header.put("docNo", hdr[1]);
            header.put("docDate", hdr[2]);
            header.put("totalAmount", hdr[3]);
            header.put("remarks", hdr[4]);
            header.put("supplierName", hdr[5]);
            header.put("companyName", hdr[6]);
            model.addAttribute("header", header);

            model.addAttribute("details", em.createNativeQuery(
                "SELECT d.item_id, i.code, i.name, d.qty, u.code, d.price, d.subtotal " +
                "FROM pur.purchase_return_dtl d " +
                "LEFT JOIN md.item i ON d.item_id = i.id " +
                "LEFT JOIN md.uom u ON d.uom_id = u.id " +
                "WHERE d.header_id = :id ORDER BY d.id")
                .setParameter("id", id).getResultList());

        } catch (Exception e) {
            model.addAttribute("error", "Gagal memuat print: " + e.getMessage());
        }
        return "ui/purchasing/purchase_return_print";
    }

    /** Peta harga & UOM default (supplier-item) yang dipakai form retur. */
    private void addPriceMaps(Model model) {
        Map<String, BigDecimal> priceMap = new HashMap<>();
        Map<String, Long> uomMap = new HashMap<>();
        try {
            List<Object[]> prices = em.createNativeQuery(
                    "SELECT supplier_id, item_id, price, uom_id FROM pur.price_list " +
                    "WHERE tenant_id = :tenantId AND company_id = :companyId")
                    .setParameter("tenantId", context.tenantId())
                    .setParameter("companyId", context.companyId())
                    .getResultList();
            for (Object[] p : prices) {
                String key = p[0] + "-" + p[1];
                priceMap.put(key, (BigDecimal) p[2]);
                if (p[3] != null) uomMap.put(key, ((Number) p[3]).longValue());
            }
        } catch (Exception e) {
            System.out.println("Gagal memuat price list: " + e.getMessage());
        }
        model.addAttribute("priceMap", priceMap);
        model.addAttribute("uomMap", uomMap);
    }

    // ============================================================
    // HELPER: Generate Doc No
    // ============================================================
    private String generateDocNo(Long compId) {
        try {
            Object result = em.createNativeQuery(
                    "SELECT COUNT(*) FROM pur.purchase_return_hdr WHERE company_id = :compId")
                    .setParameter("compId", compId).getSingleResult();
            Long count = ((Number) result).longValue() + 1;
            return String.format("RET-%d-%04d", LocalDate.now().getYear(), count);
        } catch (Exception e) {
            return "RET-" + System.currentTimeMillis();
        }
    }

    // ============================================================
    // HELPER: Get Default Warehouse
    // ============================================================
    private Long getDefaultWarehouse(Long compId) {
        try {
            Object result = em.createNativeQuery(
                    "SELECT id FROM md.warehouse WHERE company_id = :compId LIMIT 1")
                    .setParameter("compId", compId).getSingleResult();
            return ((Number) result).longValue();
        } catch (Exception e) {
            try {
                Object result = em.createNativeQuery("SELECT id FROM md.warehouse LIMIT 1")
                        .getSingleResult();
                return ((Number) result).longValue();
            } catch (Exception e2) {
                return null;
            }
        }
    }
}
