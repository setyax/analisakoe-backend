package id.analisakoe.web.ui;

import id.analisakoe.common.BusinessException;
import id.analisakoe.common.PageResponse;
import id.analisakoe.context.ContextService;
import id.analisakoe.core.menu.MenuService;
import id.analisakoe.md.entity.Customer;
import id.analisakoe.md.entity.Item;
import id.analisakoe.md.entity.Uom;
import id.analisakoe.md.entity.Warehouse;
import id.analisakoe.md.repository.CustomerRepository;
import id.analisakoe.md.repository.ItemRepository;
import id.analisakoe.md.repository.UomRepository;
import id.analisakoe.md.repository.WarehouseRepository;
import id.analisakoe.sal.dto.SalesReturnRequest;
import id.analisakoe.sal.dto.SalesReturnResponse;
import id.analisakoe.sal.service.SalesReturnService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Controller
@RequestMapping("/ui/sales/returns")
public class UiSalesReturnController {

    private final ContextService context;
    private final MenuService menuService;
    private final EntityManager em;
    private final SalesReturnService service;
    private final CustomerRepository customerRepo;
    private final WarehouseRepository warehouseRepo;
    private final ItemRepository itemRepo;
    private final UomRepository uomRepo;

    public UiSalesReturnController(ContextService context, MenuService menuService, EntityManager em,
                                   SalesReturnService service, CustomerRepository customerRepo,
                                   WarehouseRepository warehouseRepo, ItemRepository itemRepo,
                                   UomRepository uomRepo) {
        this.context = context;
        this.menuService = menuService;
        this.em = em;
        this.service = service;
        this.customerRepo = customerRepo;
        this.warehouseRepo = warehouseRepo;
        this.itemRepo = itemRepo;
        this.uomRepo = uomRepo;
    }

    @GetMapping
    @Transactional(readOnly = true)
    public String list(@RequestParam(required = false) String q,
                       @RequestParam(defaultValue = "0") int page,
                       HttpSession session, Model model) {
        SessionUser user = (SessionUser) session.getAttribute(SessionInterceptor.SESSION_USER);
        // page negatif dari query string dibatasi di sini (PageRequest.of akan melempar 500).
        PageResponse<SalesReturnResponse> data = service.list(
            q, PageRequest.of(Math.max(page, 0), 20, Sort.by(Sort.Direction.DESC, "docDate")));
        model.addAttribute("user", user);
        model.addAttribute("pageTitle", "Sales Returns");
        model.addAttribute("menus", menuService.buildTreeForUser(user.getPermissions()));
        model.addAttribute("returns", data);
        model.addAttribute("q", q);
        return "ui/sales/returns/list";
    }

    @GetMapping("/new")
    public String newForm(HttpSession session, Model model) {
        SalesReturnFormData form = new SalesReturnFormData();
        form.setDocDate(LocalDate.now());
        return formView(session, model, form, true, "New Sales Return", null);
    }

    /** Harga aktif dari master price list (md.item_price) utk autofill form retur. */
    @GetMapping("/api/item-price/{itemId}")
    @ResponseBody
    @Transactional(readOnly = true)
    public Map<String, Object> itemPrice(@PathVariable Long itemId,
                                         @RequestParam(required = false) Long uomId) {
        Map<String, Object> res = new HashMap<>();
        try {
            String sql = "SELECT ip.price, ip.currency, ip.uom_id, u.code " +
                "FROM md.item_price ip " +
                "LEFT JOIN md.uom u ON u.id = ip.uom_id " +
                "WHERE ip.item_id = :itemId " +
                "  AND ip.tenant_id = :tenantId AND ip.company_id = :compId " +
                "  AND ip.status = 'ACTIVE' " +
                "  AND ip.valid_from <= CURRENT_DATE " +
                "  AND (ip.valid_to IS NULL OR ip.valid_to >= CURRENT_DATE) " +
                (uomId != null ? "  AND ip.uom_id = :uomId " : "") +
                "ORDER BY ip.valid_from DESC LIMIT 1";

            jakarta.persistence.Query query = em.createNativeQuery(sql)
                    .setParameter("itemId", itemId)
                    .setParameter("tenantId", context.tenantId())
                    .setParameter("compId", context.companyId());
            if (uomId != null) query.setParameter("uomId", uomId);

            List<Object[]> rows = query.getResultList();

            if (rows.isEmpty()) {
                res.put("found", false);
            } else {
                Object[] r = rows.get(0);
                res.put("found", true);
                res.put("price", r[0]);
                res.put("currency", r[1]);
                res.put("uomId", r[2]);
                res.put("uomCode", r[3]);
            }
        } catch (Exception e) {
            res.put("found", false);
            res.put("error", e.getMessage());
        }
        return res;
    }

    @PostMapping
    public String create(@Valid @ModelAttribute("returnDoc") SalesReturnFormData form,
                         BindingResult binding, HttpSession session, Model model,
                         RedirectAttributes ra) {
        if (binding.hasErrors()) {
            return formView(session, model, form, true, "New Sales Return", "Periksa kembali input retur.");
        }
        try {
            service.create(toRequest(form));
            ra.addFlashAttribute("success", "Sales Return berhasil dibuat.");
            return "redirect:/ui/sales/returns";
        } catch (RuntimeException e) {
            return formView(session, model, form, true, "New Sales Return", safeMessage(e));
        }
    }

    @GetMapping("/{id}/edit")
    public String editForm(@PathVariable Long id, HttpSession session, Model model,
                           RedirectAttributes ra) {
        try {
            SalesReturnResponse r = service.get(id);
            if (!"DRAFT".equalsIgnoreCase(String.valueOf(r.status()))) {
                ra.addFlashAttribute("error", "Hanya retur berstatus DRAFT yang bisa diubah.");
                return "redirect:/ui/sales/returns";
            }
            SalesReturnFormData form = new SalesReturnFormData();
            form.setId(r.id());
            form.setDocNo(r.docNo());
            form.setDocDate(r.docDate());
            form.setCustomerId(r.customerId());
            form.setSalesInvoiceId(r.salesInvoiceId());
            form.setWarehouseId(r.warehouseId());
            form.setRemarks(r.remarks());
            form.setTaxType(r.taxType() == null ? "EXCLUDE" : r.taxType());
            for (SalesReturnResponse.Line l : r.lines()) {
                form.getItemIds().add(l.itemId());
                form.getUomIds().add(l.uomId());
                form.getQtys().add(l.qty());
                form.getPrices().add(l.price());
            }
            return formView(session, model, form, false, "Edit Sales Return", null);
        } catch (RuntimeException e) {
            ra.addFlashAttribute("error", safeMessage(e));
            return "redirect:/ui/sales/returns";
        }
    }

    @PostMapping("/{id}")
    public String update(@PathVariable Long id,
                         @Valid @ModelAttribute("returnDoc") SalesReturnFormData form,
                         BindingResult binding, HttpSession session, Model model,
                         RedirectAttributes ra) {
        if (binding.hasErrors()) {
            return formView(session, model, form, false, "Edit Sales Return", "Periksa kembali input retur.");
        }
        try {
            service.update(id, toRequest(form));
            ra.addFlashAttribute("success", "Sales Return berhasil diperbarui.");
            return "redirect:/ui/sales/returns";
        } catch (RuntimeException e) {
            return formView(session, model, form, false, "Edit Sales Return", safeMessage(e));
        }
    }

    /** Dipakai oleh tabel baru (fetch DELETE), sejajar dengan pola Item Category. */
    @DeleteMapping("/{id}")
    @ResponseBody
    public ResponseEntity<String> delete(@PathVariable Long id) {
        try {
            service.delete(id);
            return ResponseEntity.ok("");
        } catch (RuntimeException e) {
            return ResponseEntity.badRequest().body(safeMessage(e));
        }
    }

    /** Kompatibilitas dengan tombol lama yang memakai POST. */
    @PostMapping("/{id}/delete")
    public String deleteLegacy(@PathVariable Long id, RedirectAttributes ra) {
        try {
            service.delete(id);
            ra.addFlashAttribute("success", "Sales Return berhasil dihapus.");
        } catch (RuntimeException e) {
            ra.addFlashAttribute("error", safeMessage(e));
        }
        return "redirect:/ui/sales/returns";
    }

    @PostMapping("/{id}/confirm")
    @Transactional
    public String confirm(@PathVariable Long id, RedirectAttributes ra) {
        try {
            service.post(id);
            ra.addFlashAttribute("success", "Sales Return berhasil di-posting (stok & jurnal dibuat).");
        } catch (Exception e) {
            ra.addFlashAttribute("error", safeMessage(e));
        }
        return "redirect:/ui/sales/returns";
    }

    @PostMapping("/{id}/unconfirm")
    @Transactional
    public String unconfirm(@PathVariable Long id, RedirectAttributes ra) {
        try {
            service.unpost(id);
            ra.addFlashAttribute("success", "Sales Return berhasil di-unpost (stok & jurnal dibalik).");
        } catch (Exception e) {
            ra.addFlashAttribute("error", safeMessage(e));
        }
        return "redirect:/ui/sales/returns";
    }

    @PostMapping("/{id}/void")
    @Transactional
    public String voidSR(@PathVariable Long id, RedirectAttributes ra) {
        try {
            Object status = em.createNativeQuery(
                    "SELECT status FROM sal.sales_return_hdr WHERE id = :id "
                    + "AND tenant_id = :tenantId AND company_id = :compId")
                .setParameter("id", id)
                .setParameter("tenantId", context.tenantId())
                .setParameter("compId", context.companyId())
                .getSingleResult();
            if ("POSTED".equals(String.valueOf(status))) {
                throw new BusinessException("Retur sudah POSTED. Lakukan unpost terlebih dahulu sebelum void.");
            }
            em.createNativeQuery("UPDATE sal.sales_return_hdr SET status = 'VOID' WHERE id = :id "
                    + "AND tenant_id = :tenantId AND company_id = :compId")
                .setParameter("id", id)
                .setParameter("tenantId", context.tenantId())
                .setParameter("compId", context.companyId())
                .executeUpdate();
            ra.addFlashAttribute("success", "Sales Return berhasil di-void.");
        } catch (Exception e) {
            ra.addFlashAttribute("error", safeMessage(e));
        }
        return "redirect:/ui/sales/returns";
    }

    private SalesReturnRequest toRequest(SalesReturnFormData form) {
        int n = form.getItemIds().size();
        if (n == 0) throw new BusinessException("Minimal 1 item diretur");
        if (form.getUomIds().size() != n || form.getQtys().size() != n || form.getPrices().size() != n) {
            throw new BusinessException("Jumlah item, UoM, qty, dan harga tidak sama.");
        }
        List<SalesReturnRequest.Line> lines = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            lines.add(new SalesReturnRequest.Line(
                form.getItemIds().get(i), form.getUomIds().get(i),
                form.getQtys().get(i), form.getPrices().get(i)));
        }
        return new SalesReturnRequest(form.getDocDate(), form.getCustomerId(), form.getSalesInvoiceId(),
            form.getWarehouseId(), form.getRemarks(), form.getTaxType(), lines);
    }

    private String formView(HttpSession session, Model model, SalesReturnFormData form,
                            boolean isNew, String pageTitle, String error) {
        SessionUser user = (SessionUser) session.getAttribute(SessionInterceptor.SESSION_USER);
        Long tenantId = context.tenantId();
        Long companyId = context.companyId();
        model.addAttribute("user", user);
        model.addAttribute("pageTitle", pageTitle);
        model.addAttribute("menus", menuService.buildTreeForUser(user.getPermissions()));
        model.addAttribute("returnDoc", form);
        model.addAttribute("isNew", isNew);
        model.addAttribute("customers", customerRepo.findByTenantIdAndCompanyIdAndDeletedAtIsNull(
            tenantId, companyId, PageRequest.of(0, 100)).getContent());
        model.addAttribute("warehouses", warehouseRepo.findByTenantIdAndCompanyId(
            tenantId, companyId, PageRequest.of(0, 100)).getContent());
        model.addAttribute("items", itemRepo.findByTenantIdAndDeletedAtIsNull(
            tenantId, PageRequest.of(0, 100)).getContent());
        model.addAttribute("uoms", uomRepo.findByTenantId(tenantId, PageRequest.of(0, 100)).getContent());
        model.addAttribute("today", LocalDate.now());
        if (error != null) model.addAttribute("error", error);
        return "ui/sales/returns/form";
    }

    /** Hanya pesan domain yang aman; detail DB/stack tidak dikirim ke klien. */
    private static String safeMessage(Exception e) {
        if (e instanceof BusinessException || e instanceof EntityNotFoundException
                || e instanceof IllegalArgumentException) {
            return e.getMessage() == null ? "Gagal memproses sales return" : e.getMessage();
        }
        return "Gagal memproses sales return. Periksa data dan coba lagi.";
    }

    public static class SalesReturnFormData {
        private Long id;
        private String docNo;

        @NotNull(message = "Tanggal wajib")
        private LocalDate docDate;

        @NotNull(message = "Customer wajib")
        private Long customerId;

        private Long salesInvoiceId;

        @NotNull(message = "Gudang wajib")
        @Positive(message = "Gudang tidak valid")
        private Long warehouseId;

        private String remarks;
        private String taxType = "EXCLUDE";
        private List<Long> itemIds = new ArrayList<>();
        private List<Long> uomIds = new ArrayList<>();
        private List<BigDecimal> qtys = new ArrayList<>();
        private List<BigDecimal> prices = new ArrayList<>();

        public Long getId() { return id; }
        public void setId(Long v) { this.id = v; }
        public String getDocNo() { return docNo; }
        public void setDocNo(String v) { this.docNo = v; }
        public LocalDate getDocDate() { return docDate; }
        public void setDocDate(LocalDate v) { this.docDate = v; }
        public Long getCustomerId() { return customerId; }
        public void setCustomerId(Long v) { this.customerId = v; }
        public Long getSalesInvoiceId() { return salesInvoiceId; }
        public void setSalesInvoiceId(Long v) { this.salesInvoiceId = v; }
        public Long getWarehouseId() { return warehouseId; }
        public void setWarehouseId(Long v) { this.warehouseId = v; }
        public String getRemarks() { return remarks; }
        public void setRemarks(String v) { this.remarks = v; }
        public String getTaxType() { return taxType; }
        public void setTaxType(String v) { this.taxType = v; }
        public List<Long> getItemIds() { return itemIds; }
        public void setItemIds(List<Long> v) { this.itemIds = v; }
        public List<Long> getUomIds() { return uomIds; }
        public void setUomIds(List<Long> v) { this.uomIds = v; }
        public List<BigDecimal> getQtys() { return qtys; }
        public void setQtys(List<BigDecimal> v) { this.qtys = v; }
        public List<BigDecimal> getPrices() { return prices; }
        public void setPrices(List<BigDecimal> v) { this.prices = v; }
    }
}
