package id.analisakoe.web.ui;

import id.analisakoe.context.ContextService;
import id.analisakoe.core.menu.MenuService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.servlet.http.HttpSession;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * AP Aging Report (Umur Hutang Usaha) — read-only, terisolasi per tenant &amp; company.
 * Melengkapi AR Aging di folder navigasi "Reports &amp; Analytics".
 */
@Controller
@RequestMapping("/ui/finance/reports/ap-aging")
public class UiApAgingReportController {

    @PersistenceContext
    private EntityManager em;

    private final MenuService menuService;
    private final ContextService context;

    public UiApAgingReportController(MenuService menuService, ContextService context) {
        this.menuService = menuService;
        this.context = context;
    }

    @GetMapping
    public String apAging(HttpSession session, Model model) {
        SessionUser user = (SessionUser) session.getAttribute(SessionInterceptor.SESSION_USER);
        if (user == null) {
            return "redirect:/ui/login";
        }
        Long tenantId = context.tenantId();
        Long companyId = context.companyId();

        model.addAttribute("user", user);
        model.addAttribute("pageTitle", "AP Aging Report");
        model.addAttribute("menus", menuService.buildTreeForUser(user.getPermissions()));

        List<Map<String, Object>> rows = new ArrayList<>();
        BigDecimal totalOutstanding = BigDecimal.ZERO;
        try {
            List<Object[]> result = em.createNativeQuery("""
                    SELECT s.name AS supplier_name,
                           h.doc_no,
                           h.invoice_date,
                           h.due_date,
                           (h.total_amount - COALESCE(h.paid_amount, 0)) AS outstanding,
                           (CURRENT_DATE - h.due_date) AS overdue_days,
                           CASE
                               WHEN (CURRENT_DATE - h.due_date) <= 0 THEN 'Belum Jatuh Tempo'
                               WHEN (CURRENT_DATE - h.due_date) <= 30 THEN '1-30 Hari'
                               WHEN (CURRENT_DATE - h.due_date) <= 60 THEN '31-60 Hari'
                               WHEN (CURRENT_DATE - h.due_date) <= 90 THEN '61-90 Hari'
                               ELSE '> 90 Hari'
                           END AS category
                    FROM pur.purchase_invoice_hdr h
                    JOIN md.supplier s ON s.id = h.supplier_id
                     AND s.tenant_id = :tenantId
                     AND s.company_id = :companyId
                    WHERE h.tenant_id = :tenantId
                      AND h.company_id = :companyId
                      AND UPPER(TRIM(h.status)) IN ('POSTED', 'PAID')
                      AND (h.total_amount - COALESCE(h.paid_amount, 0)) > 0
                    ORDER BY h.due_date ASC
                    """)
                    .setParameter("tenantId", tenantId)
                    .setParameter("companyId", companyId)
                    .getResultList();

            for (Object[] r : result) {
                BigDecimal outstanding = r[4] == null ? BigDecimal.ZERO : new BigDecimal(r[4].toString());
                Map<String, Object> m = new HashMap<>();
                m.put("supplierName", r[0] == null ? "-" : r[0].toString());
                m.put("docNo", r[1] == null ? "-" : r[1].toString());
                m.put("invoiceDate", ld(r[2]));
                m.put("dueDate", ld(r[3]));
                m.put("outstanding", outstanding);
                m.put("overdueDays", r[5] == null ? 0L : ((Number) r[5]).longValue());
                m.put("category", r[6] == null ? "-" : r[6].toString());
                rows.add(m);
                totalOutstanding = totalOutstanding.add(outstanding);
            }
        } catch (Exception e) {
            model.addAttribute("error", "Gagal memuat AP Aging: " + e.getMessage());
        }

        model.addAttribute("agingData", rows);
        model.addAttribute("totalOutstanding", totalOutstanding);
        return "ui/finance/ap_aging_report";
    }

    private static java.time.LocalDate ld(Object o) {
        if (o == null) return null;
        if (o instanceof java.sql.Date d) return d.toLocalDate();
        if (o instanceof java.sql.Timestamp t) return t.toLocalDateTime().toLocalDate();
        if (o instanceof java.time.LocalDate d) return d;
        return null;
    }
}
