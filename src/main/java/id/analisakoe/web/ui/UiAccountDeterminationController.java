package id.analisakoe.web.ui;

import id.analisakoe.context.ContextService;
import id.analisakoe.core.menu.MenuService;
import id.analisakoe.fin.service.AccountDeterminationService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.List;

/**
 * UI pengelolaan Account Determination (seting SAP OBYC):
 * daftar pemetaan (module, trx_key, account_role) -> account_code
 * milik tenant & company aktif, dengan filter per modul,
 * update account_code, dan Generate Default Mapping.
 */
@Controller
@RequestMapping("/ui/finance/account-determination")
public class UiAccountDeterminationController {

    private static final List<String> MODULES = List.of("FI", "MM", "SD", "HR");

    @Autowired
    private ContextService context;

    @PersistenceContext
    private EntityManager em;

    private final MenuService menuService;
    private final AccountDeterminationService accDetService;

    public UiAccountDeterminationController(MenuService menuService,
                                            AccountDeterminationService accDetService) {
        this.menuService = menuService;
        this.accDetService = accDetService;
    }

    @GetMapping
    public String list(@RequestParam(required = false) String module,
                       HttpSession session, Model model) {
        SessionUser user = (SessionUser) session.getAttribute(SessionInterceptor.SESSION_USER);
        Long tenantId = context.tenantId();
        Long compId = context.companyId();

        model.addAttribute("user", user);
        model.addAttribute("pageTitle", "Account Determination");
        model.addAttribute("menus", menuService.buildTreeForUser(user.getPermissions()));
        model.addAttribute("modules", MODULES);
        model.addAttribute("activeModule", (module == null || module.isBlank()) ? null : module.toUpperCase());

        // Mapping milik tenant/company aktif, opsional difilter per modul.
        // COA saat ini di-join untuk menampilkan kode + nama akun terpasang.
        StringBuilder sql = new StringBuilder(
            "SELECT ad.id, ad.module, ad.trx_key, ad.account_role, " +
            "       COALESCE(ad.account_code,'-'), COALESCE(c.name,'(belum dipetakan)'), " +
            "       ad.is_active, ad.valuation_class " +
            "FROM fin.account_determination ad " +
            "LEFT JOIN fin.chart_of_account c " +
            "       ON c.tenant_id = ad.tenant_id AND c.company_id = ad.company_id " +
            "      AND c.code = ad.account_code " +
            "WHERE ad.tenant_id = :tenantId AND ad.company_id = :compId ");
        if (module != null && !module.isBlank()) {
            sql.append("AND ad.module = :module ");
        }
        sql.append("ORDER BY ad.module, ad.trx_key, ad.valuation_class, ad.account_role");

        var q = em.createNativeQuery(sql.toString())
            .setParameter("tenantId", tenantId)
            .setParameter("compId", compId);
        if (module != null && !module.isBlank()) {
            q.setParameter("module", module.toUpperCase());
        }
        model.addAttribute("items", q.getResultList());

        // Daftar COA aktif & bukan header untuk dropdown update
        model.addAttribute("coas", em.createNativeQuery(
                "SELECT code, code || ' - ' || name FROM fin.chart_of_account " +
                "WHERE tenant_id = :tenantId AND company_id = :compId " +
                "AND status = 'ACTIVE' AND is_header = false ORDER BY code")
            .setParameter("tenantId", tenantId)
            .setParameter("compId", compId)
            .getResultList());

        return "ui/finance/account_determination";
    }

    @Transactional
    @PostMapping("/save")
    public String save(@RequestParam Long id,
                       @RequestParam String accountCode,
                       HttpSession session, RedirectAttributes ra) {
        SessionUser user = (SessionUser) session.getAttribute(SessionInterceptor.SESSION_USER);
        Long tenantId = context.tenantId();
        Long compId = context.companyId();
        try {
            // Validasi: COA harus ada, aktif, milik tenant/company aktif, dan BUKAN header
            List<?> coa = em.createNativeQuery(
                    "SELECT code, is_header, status FROM fin.chart_of_account " +
                    "WHERE tenant_id = :tenantId AND company_id = :compId AND code = :code")
                .setParameter("tenantId", tenantId)
                .setParameter("compId", compId)
                .setParameter("code", accountCode)
                .getResultList();
            if (coa.isEmpty())
                throw new IllegalStateException("COA " + accountCode + " tidak ditemukan di company ini.");
            Object[] row = (Object[]) coa.get(0);
            if (Boolean.TRUE.equals(row[1]))
                throw new IllegalStateException("COA " + accountCode + " adalah akun header — tidak boleh dipakai posting.");
            if (!"ACTIVE".equals(String.valueOf(row[2])))
                throw new IllegalStateException("COA " + accountCode + " tidak aktif.");

            int updated = em.createNativeQuery(
                    "UPDATE fin.account_determination SET account_code = :code, " +
                    "updated_by = :userId, updated_at = now() " +
                    "WHERE id = :id AND tenant_id = :tenantId AND company_id = :compId")
                .setParameter("code", accountCode)
                .setParameter("userId", user != null ? user.getId() : null)
                .setParameter("id", id)
                .setParameter("tenantId", tenantId)
                .setParameter("compId", compId)
                .executeUpdate();
            if (updated == 0) throw new IllegalStateException("Mapping tidak ditemukan.");

            ra.addFlashAttribute("success", "Mapping akun berhasil diupdate.");
        } catch (Exception e) {
            ra.addFlashAttribute("error", "Gagal simpan: " + rootMessage(e));
        }
        return "redirect:/ui/finance/account-determination";
    }

    /** Tambah aturan spesifik (valuation class) — upsert pada kunci unik 5 kolom. */
    @Transactional
    @PostMapping("/add")
    public String addRule(@RequestParam String module,
                          @RequestParam String trxKey,
                          @RequestParam String accountRole,
                          @RequestParam String valuationClass,
                          @RequestParam String accountCode,
                          HttpSession session, RedirectAttributes ra) {
        SessionUser user = (SessionUser) session.getAttribute(SessionInterceptor.SESSION_USER);
        Long tenantId = context.tenantId();
        Long compId = context.companyId();
        try {
            String mod = module.trim().toUpperCase();
            String vc = valuationClass.trim().toUpperCase();
            if (!List.of("FI", "MM", "SD", "HR").contains(mod))
                throw new IllegalStateException("Module harus FI/MM/SD/HR.");
            if (trxKey.isBlank() || accountRole.isBlank())
                throw new IllegalStateException("Event (trx_key) dan role wajib diisi.");
            if (vc.isBlank()) vc = "DEFAULT";

            // Validasi COA: ada, aktif, bukan header, milik tenant/company aktif
            List<?> coa = em.createNativeQuery(
                    "SELECT is_header, status FROM fin.chart_of_account " +
                    "WHERE tenant_id = :tenantId AND company_id = :compId AND code = :code")
                .setParameter("tenantId", tenantId).setParameter("compId", compId)
                .setParameter("code", accountCode).getResultList();
            if (coa.isEmpty())
                throw new IllegalStateException("COA " + accountCode + " tidak ditemukan di company ini.");
            Object[] row = (Object[]) coa.get(0);
            if (Boolean.TRUE.equals(row[0]))
                throw new IllegalStateException("COA " + accountCode + " adalah akun header — tidak boleh dipakai posting.");
            if (!"ACTIVE".equals(String.valueOf(row[1])))
                throw new IllegalStateException("COA " + accountCode + " tidak aktif.");

            em.createNativeQuery(
                    "INSERT INTO fin.account_determination " +
                    "(tenant_id, company_id, module, trx_key, account_role, valuation_class, account_code, is_active, created_by) " +
                    "VALUES (:tenantId, :compId, :module, :trxKey, :role, :vc, :code, true, :userId) " +
                    "ON CONFLICT (tenant_id, company_id, trx_key, account_role, valuation_class) DO UPDATE SET " +
                    "module = EXCLUDED.module, account_code = EXCLUDED.account_code, " +
                    "is_active = true, updated_by = :userId, updated_at = now()")
                .setParameter("tenantId", tenantId).setParameter("compId", compId)
                .setParameter("module", mod).setParameter("trxKey", trxKey.trim())
                .setParameter("role", accountRole.trim()).setParameter("vc", vc)
                .setParameter("code", accountCode)
                .setParameter("userId", user != null ? user.getId() : null)
                .executeUpdate();

            ra.addFlashAttribute("success", "Aturan " + mod + "/" + trxKey + "/" + accountRole
                + " (VC " + vc + ") tersimpan.");
        } catch (Exception e) {
            ra.addFlashAttribute("error", "Gagal simpan aturan: " + rootMessage(e));
        }
        return "redirect:/ui/finance/account-determination";
    }

    /** Nonaktifkan aturan (is_active = false) agar resolusi fallback ke DEFAULT. */
    @Transactional
    @PostMapping("/{id}/deactivate")
    public String deactivate(@PathVariable Long id, RedirectAttributes ra) {
        int updated = em.createNativeQuery(
                "UPDATE fin.account_determination SET is_active = false, updated_at = now() " +
                "WHERE id = :id AND tenant_id = :tenantId AND company_id = :compId")
            .setParameter("id", id).setParameter("tenantId", context.tenantId())
            .setParameter("compId", context.companyId())
            .executeUpdate();
        ra.addFlashAttribute(updated > 0 ? "success" : "error",
            updated > 0 ? "Aturan dinonaktifkan (fallback ke DEFAULT aktif)." : "Aturan tidak ditemukan.");
        return "redirect:/ui/finance/account-determination";
    }

    @Transactional
    @PostMapping("/generate-defaults")
    public String generateDefaults(HttpSession session, RedirectAttributes ra) {
        SessionUser user = (SessionUser) session.getAttribute(SessionInterceptor.SESSION_USER);
        try {
            int created = accDetService.generateDefaults(
                context.tenantId(), context.companyId(),
                user != null ? user.getId() : null);
            ra.addFlashAttribute("success",
                created > 0
                    ? "Generate default selesai: " + created + " mapping baru dibuat."
                    : "Tidak ada mapping baru — semua default sudah ada (atau COA-nya belum tersedia).");
        } catch (Exception e) {
            ra.addFlashAttribute("error", "Gagal generate default: " + rootMessage(e));
        }
        return "redirect:/ui/finance/account-determination";
    }

    private String rootMessage(Throwable t) {
        Throwable c = t;
        while (c.getCause() != null) c = c.getCause();
        return c.getMessage();
    }
}
