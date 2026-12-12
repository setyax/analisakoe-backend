package id.analisakoe.web.ui;

import id.analisakoe.context.ContextHolder;
import id.analisakoe.context.RequestContext;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/**
 * Menyediakan badge "Company Code - Name" (dari core.company berdasarkan
 * company_id aktif) untuk semua halaman UI, agar user selalu jelas berada
 * di company/cabang mana. Dipakai template master data (COA, Customer, Supplier).
 */
@ControllerAdvice(basePackages = "id.analisakoe.web.ui")
public class CompanyBadgeAdvice {

    @PersistenceContext
    private EntityManager em;

    @ModelAttribute("companyBadge")
    public String companyBadge() {
        RequestContext ctx = ContextHolder.get();
        if (ctx == null || ctx.companyId() == null || ctx.tenantId() == null) {
            return null;
        }
        try {
            Object v = em.createNativeQuery(
                    "SELECT code || ' - ' || name FROM core.company WHERE id = :id AND tenant_id = :tenantId")
                .setParameter("id", ctx.companyId())
                .setParameter("tenantId", ctx.tenantId())
                .getResultList().stream().findFirst().orElse(null);
            return v == null ? null : String.valueOf(v);
        } catch (Exception e) {
            return null; // badge bersifat kosmetik — jangan gagalkan halaman
        }
    }
}
