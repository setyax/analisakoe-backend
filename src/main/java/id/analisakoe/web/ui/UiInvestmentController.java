package id.analisakoe.web.ui;

import id.analisakoe.common.BusinessException;
import id.analisakoe.common.PageResponse;
import id.analisakoe.context.ContextService;
import id.analisakoe.core.menu.MenuService;
import id.analisakoe.fin.dto.InvestmentRequest;
import id.analisakoe.fin.dto.InvestmentResponse;
import id.analisakoe.fin.service.InvestmentRevaluationService;
import id.analisakoe.fin.service.InvestmentService;
import jakarta.persistence.EntityNotFoundException;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.math.BigDecimal;
import java.time.LocalDate;

/** UI CRUD Investasi + aksi revaluasi FVTPL yang sudah ada di domain. */
@Controller
@RequestMapping("/ui/finance/investments")
public class UiInvestmentController {

    private final ContextService context;
    private final MenuService menuService;
    private final InvestmentService service;
    private final InvestmentRevaluationService revaluationService;

    public UiInvestmentController(ContextService context, MenuService menuService,
                                  InvestmentService service,
                                  InvestmentRevaluationService revaluationService) {
        this.context = context;
        this.menuService = menuService;
        this.service = service;
        this.revaluationService = revaluationService;
    }

    @GetMapping
    public String list(@RequestParam(required = false) String q,
                       @RequestParam(defaultValue = "0") int page,
                       HttpSession session, Model model) {
        SessionUser user = (SessionUser) session.getAttribute(SessionInterceptor.SESSION_USER);
        // Clamp: PageRequest.of melempar exception untuk page negatif.
        PageResponse<InvestmentResponse> data = service.list(
            q, PageRequest.of(Math.max(page, 0), 20, Sort.by(Sort.Direction.ASC, "code")));
        model.addAttribute("user", user);
        model.addAttribute("pageTitle", "Investasi");
        model.addAttribute("menus", menuService.buildTreeForUser(user.getPermissions()));
        model.addAttribute("investments", data);
        model.addAttribute("q", q);
        model.addAttribute("today", LocalDate.now());
        return "ui/finance/investments/list";
    }

    @GetMapping("/new")
    public String newForm(HttpSession session, Model model) {
        InvestmentForm form = new InvestmentForm();
        form.setStatus("ACTIVE");
        return formView(session, model, form, true, "Tambah Investasi", null);
    }

    @PostMapping
    public String create(@Valid @ModelAttribute("invForm") InvestmentForm form,
                         BindingResult binding, HttpSession session, Model model,
                         RedirectAttributes ra) {
        if (binding.hasErrors()) {
            return formView(session, model, form, true, "Tambah Investasi", "Periksa kembali input investasi.");
        }
        try {
            service.create(toRequest(form));
            ra.addFlashAttribute("success", "Investasi berhasil dibuat.");
            return "redirect:/ui/finance/investments";
        } catch (RuntimeException e) {
            return formView(session, model, form, true, "Tambah Investasi", safeMessage(e));
        }
    }

    @GetMapping("/{id}/edit")
    public String editForm(@PathVariable Long id, HttpSession session, Model model,
                           RedirectAttributes ra) {
        try {
            InvestmentResponse inv = service.get(id);
            InvestmentForm form = new InvestmentForm();
            form.setId(inv.id());
            form.setCode(inv.code());
            form.setName(inv.name());
            form.setAcquisitionDate(inv.acquisitionDate());
            form.setBookValue(inv.bookValue());
            form.setLastFairValue(inv.lastFairValue());
            form.setStatus(inv.status());
            return formView(session, model, form, false, "Ubah Investasi", null);
        } catch (RuntimeException e) {
            ra.addFlashAttribute("error", safeMessage(e));
            return "redirect:/ui/finance/investments";
        }
    }

    @PostMapping("/{id}")
    public String update(@PathVariable Long id,
                         @Valid @ModelAttribute("invForm") InvestmentForm form,
                         BindingResult binding, HttpSession session, Model model,
                         RedirectAttributes ra) {
        if (binding.hasErrors()) {
            return formView(session, model, form, false, "Ubah Investasi", "Periksa kembali input investasi.");
        }
        try {
            service.update(id, toRequest(form));
            ra.addFlashAttribute("success", "Investasi berhasil diperbarui.");
            return "redirect:/ui/finance/investments";
        } catch (RuntimeException e) {
            return formView(session, model, form, false, "Ubah Investasi", safeMessage(e));
        }
    }

    /** Dipakai tabel baru (fetch DELETE), sejajar dengan pola Item Category. */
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
            ra.addFlashAttribute("success", "Investasi berhasil dihapus.");
        } catch (RuntimeException e) {
            ra.addFlashAttribute("error", safeMessage(e));
        }
        return "redirect:/ui/finance/investments";
    }

    /** Revaluasi FVTPL: action workflow, bukan CRUD (jurnal dibuat oleh domain service). */
    @PostMapping("/revaluate")
    public String revaluate(@RequestParam("id") Long id,
                            @RequestParam("revalDate") String revalDate,
                            @RequestParam("newFairValue") String newFairValue,
                            RedirectAttributes ra) {
        try {
            revaluationService.revaluate(
                id, new BigDecimal(newFairValue), LocalDate.parse(revalDate));
            ra.addFlashAttribute("success", "Revaluasi investasi berhasil dibuat.");
        } catch (RuntimeException e) {
            ra.addFlashAttribute("error", safeMessage(e));
        }
        return "redirect:/ui/finance/investments";
    }

    private InvestmentRequest toRequest(InvestmentForm form) {
        return new InvestmentRequest(form.getCode(), form.getName(), form.getAcquisitionDate(),
            form.getBookValue(), form.getLastFairValue(), form.getStatus());
    }

    private String formView(HttpSession session, Model model, InvestmentForm form,
                            boolean isNew, String pageTitle, String error) {
        SessionUser user = (SessionUser) session.getAttribute(SessionInterceptor.SESSION_USER);
        model.addAttribute("user", user);
        model.addAttribute("pageTitle", pageTitle);
        model.addAttribute("menus", menuService.buildTreeForUser(user.getPermissions()));
        model.addAttribute("invForm", form);
        model.addAttribute("isNew", isNew);
        model.addAttribute("today", LocalDate.now());
        if (error != null) model.addAttribute("error", error);
        return "ui/finance/investments/form";
    }

    /** Hanya pesan dari exception domain yang aman; detail DB/stack tidak dikirim ke klien. */
    private static String safeMessage(Exception e) {
        if (e instanceof BusinessException || e instanceof EntityNotFoundException
                || e instanceof IllegalArgumentException || e instanceof NumberFormatException) {
            return e.getMessage() == null ? "Gagal memproses investasi" : e.getMessage();
        }
        return "Gagal memproses investasi. Periksa data dan coba lagi.";
    }

    public static class InvestmentForm {
        private Long id;

        @NotBlank(message = "Kode wajib")
        private String code;

        @NotBlank(message = "Nama wajib")
        private String name;

        @NotNull(message = "Tanggal akuisisi wajib")
        private LocalDate acquisitionDate;

        @NotNull(message = "Nilai tercatat wajib")
        @DecimalMin(value = "0", message = "Nilai tercatat tidak boleh negatif")
        private BigDecimal bookValue;

        @NotNull(message = "Nilai wajar terakhir wajib")
        @DecimalMin(value = "0", message = "Nilai wajar tidak boleh negatif")
        private BigDecimal lastFairValue;

        @NotBlank(message = "Status wajib")
        private String status;

        public Long getId() { return id; }
        public void setId(Long v) { this.id = v; }
        public String getCode() { return code; }
        public void setCode(String v) { this.code = v; }
        public String getName() { return name; }
        public void setName(String v) { this.name = v; }
        public LocalDate getAcquisitionDate() { return acquisitionDate; }
        public void setAcquisitionDate(LocalDate v) { this.acquisitionDate = v; }
        public BigDecimal getBookValue() { return bookValue; }
        public void setBookValue(BigDecimal v) { this.bookValue = v; }
        public BigDecimal getLastFairValue() { return lastFairValue; }
        public void setLastFairValue(BigDecimal v) { this.lastFairValue = v; }
        public String getStatus() { return status; }
        public void setStatus(String v) { this.status = v; }
    }
}
