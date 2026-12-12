package id.analisakoe.web.ui;

import id.analisakoe.admin.service.CompanyCopyWizardService;
import id.analisakoe.context.ContextService;
import id.analisakoe.core.menu.MenuService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.servlet.http.HttpSession;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.List;

/**
 * Wizard Copy Setup Antar Company (seting SAP Copy Company):
 * salin COA / Account Determination / Customer / Supplier dari
 * company sumber ke company tujuan dalam tenant yang sama.
 */
@Controller
@RequestMapping("/ui/admin/company-copy-wizard")
public class UiCompanyCopyWizardController {

    @PersistenceContext
    private EntityManager em;

    private final MenuService menuService;
    private final CompanyCopyWizardService copyService;
    private final ContextService context;

    public UiCompanyCopyWizardController(MenuService menuService,
                                         CompanyCopyWizardService copyService,
                                         ContextService context) {
        this.menuService = menuService;
        this.copyService = copyService;
        this.context = context;
    }

    @Transactional
    @GetMapping
    public String page(HttpSession session, Model model) {
        SessionUser user = (SessionUser) session.getAttribute(SessionInterceptor.SESSION_USER);
        Long tenantId = context.tenantId();
        Long compId = context.companyId();

        model.addAttribute("user", user);
        model.addAttribute("pageTitle", "Copy Setup Company");
        model.addAttribute("menus", menuService.buildTreeForUser(user.getPermissions()));

        // Daftar company milik tenant aktif (konteks company di-RESET agar
        // RLS hanya menyaring tenant — sama seperti daftar switch company)
        em.createNativeQuery("RESET app.company_id").executeUpdate();
        model.addAttribute("companies", em.createNativeQuery(
                "SELECT id, code || ' - ' || name FROM core.company " +
                "WHERE tenant_id = :tenantId AND status = 'ACTIVE' ORDER BY code")
            .setParameter("tenantId", tenantId).getResultList());
        model.addAttribute("activeCompanyId", compId);

        return "ui/admin/company_copy_wizard";
    }

    @Transactional
    @PostMapping("/copy")
    public String copy(@RequestParam Long sourceCompanyId,
                       @RequestParam Long targetCompanyId,
                       @RequestParam(required = false) Boolean copyCoa,
                       @RequestParam(required = false) Boolean copyAccDet,
                       @RequestParam(required = false) Boolean copyCustomers,
                       @RequestParam(required = false) Boolean copySuppliers,
                       HttpSession session, RedirectAttributes ra) {
        SessionUser user = (SessionUser) session.getAttribute(SessionInterceptor.SESSION_USER);
        try {
            var opt = new CompanyCopyWizardService.CopyOptions(
                Boolean.TRUE.equals(copyCoa),
                Boolean.TRUE.equals(copyAccDet),
                Boolean.TRUE.equals(copyCustomers),
                Boolean.TRUE.equals(copySuppliers));
            var res = copyService.copy(context.tenantId(),
                user != null ? user.getId() : null,
                sourceCompanyId, targetCompanyId, opt);

            StringBuilder sb = new StringBuilder("Copy selesai: ");
            if (opt.coa()) sb.append("COA ").append(res.coaCopied()).append(" akun baru (parent remapped ")
                .append(res.coaParentRemapped()).append("), ");
            if (opt.accountDetermination()) sb.append("Account Determination ")
                .append(res.accDetCopied()).append(" mapping")
                .append(res.accDetSkippedNoCoa() > 0 ? " (dilewati " + res.accDetSkippedNoCoa() + " — COA tak ada di target)" : "")
                .append(", ");
            if (opt.customers()) sb.append("Customer ").append(res.customersCopied())
                .append(" baru / dilewati ").append(res.customersSkipped()).append(", ");
            if (opt.suppliers()) sb.append("Supplier ").append(res.suppliersCopied())
                .append(" baru / dilewati ").append(res.suppliersSkipped()).append(", ");
            ra.addFlashAttribute("success", sb.toString());
        } catch (Exception e) {
            Throwable c = e;
            while (c.getCause() != null && c.getCause() != c) c = c.getCause();
            ra.addFlashAttribute("error", "Gagal copy: " + c.getMessage());
        }
        return "redirect:/ui/admin/company-copy-wizard";
    }
}
