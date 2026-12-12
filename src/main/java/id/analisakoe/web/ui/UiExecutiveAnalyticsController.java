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
import org.springframework.web.bind.annotation.RequestParam;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Pusat Analitik Eksekutif (Executive Analytics Center).
 *
 * <p>Read-only dashboard yang menghitung 4 KPI SAP standar:
 * <ol>
 *   <li>Sales &amp; Gross Margin (Omzet, HPP, Laba Kotor, Margin %)</li>
 *   <li>Overdue AR &gt; 30 hari + Top 5 customer menunggak</li>
 *   <li>Dead / Slow-moving stock &gt; 90 hari + nilai modal tertahan</li>
 *   <li>Purchasing spend per supplier + price variance PO vs Invoice</li>
 * </ol>
 *
 * <p>Seluruh query difilter ketat dengan {@code tenant_id AND company_id} yang
 * diambil dari {@link ContextService} (session UI). Tidak ada operasi tulis.</p>
 */
@Controller
@RequestMapping("/ui/reports/executive-analytics")
public class UiExecutiveAnalyticsController {

    private static final BigDecimal HUNDRED = new BigDecimal("100");

    @PersistenceContext
    private EntityManager em;

    private final MenuService menuService;
    private final ContextService context;

    public UiExecutiveAnalyticsController(MenuService menuService, ContextService context) {
        this.menuService = menuService;
        this.context = context;
    }

    @GetMapping
    public String index(@RequestParam(required = false) String fromDate,
                        @RequestParam(required = false) String toDate,
                        HttpSession session,
                        Model model) {

        SessionUser user = (SessionUser) session.getAttribute(SessionInterceptor.SESSION_USER);
        if (user == null) {
            return "redirect:/ui/login";
        }

        Long tenantId = context.tenantId();
        Long companyId = context.companyId();
        if (tenantId == null || companyId == null) {
            throw new IllegalStateException("Tenant/company aktif tidak tersedia untuk request ini.");
        }

        LocalDate[] range = resolveRange(fromDate, toDate, model);
        LocalDate start = range[0];
        LocalDate end = range[1];

        model.addAttribute("user", user);
        model.addAttribute("pageTitle", "Executive Analytics");
        model.addAttribute("menus", menuService.buildTreeForUser(user.getPermissions()));
        model.addAttribute("fromDate", start.toString());
        model.addAttribute("toDate", end.toString());
        model.addAttribute("deadStockCutoff", end.minusDays(90).toString());
        model.addAttribute("overdueCutoff", end.minusDays(30).toString());

        List<String> warnings = new ArrayList<>();

        // ---------------- KPI 1: Sales & Gross Margin ----------------
        BigDecimal revenue = BigDecimal.ZERO;
        BigDecimal cogs = BigDecimal.ZERO;
        long invoiceCount = 0;
        try {
            Object[] sales = (Object[]) em.createNativeQuery("""
                    SELECT COALESCE(SUM(COALESCE(h.subtotal, h.total_amount - COALESCE(h.tax_amount, 0))), 0) AS revenue,
                           COUNT(*) AS invoice_count
                    FROM sal.sales_invoice_hdr h
                    WHERE h.tenant_id = :tenantId
                      AND h.company_id = :companyId
                      AND UPPER(TRIM(h.status)) = 'POSTED'
                      AND h.doc_date BETWEEN :fromDate AND :toDate
                    """)
                    .setParameter("tenantId", tenantId)
                    .setParameter("companyId", companyId)
                    .setParameter("fromDate", start)
                    .setParameter("toDate", end)
                    .getSingleResult();
            revenue = bd(sales[0]);
            invoiceCount = lg(sales[1]);

            Object cogsValue = em.createNativeQuery("""
                    SELECT COALESCE(SUM(jd.debit - jd.credit), 0)
                    FROM fin.journal_hdr jh
                    JOIN fin.journal_dtl jd ON jd.header_id = jh.id
                    JOIN fin.chart_of_account coa ON coa.id = jd.account_id
                    WHERE jh.tenant_id = :tenantId
                      AND jh.company_id = :companyId
                      AND UPPER(TRIM(jh.status)) = 'POSTED'
                      AND UPPER(TRIM(jh.journal_type)) = 'COGS'
                      AND jh.doc_date BETWEEN :fromDate AND :toDate
                      AND coa.tenant_id = :tenantId
                      AND coa.company_id = :companyId
                      AND coa.account_type = 'EXPENSE'
                    """)
                    .setParameter("tenantId", tenantId)
                    .setParameter("companyId", companyId)
                    .setParameter("fromDate", start)
                    .setParameter("toDate", end)
                    .getSingleResult();
            cogs = bd(cogsValue);
        } catch (Exception e) {
            warnings.add("KPI Sales & Gross Margin gagal dihitung: " + rootMessage(e));
        }
        BigDecimal grossProfit = revenue.subtract(cogs);
        BigDecimal grossMarginPct = revenue.signum() > 0
                ? grossProfit.multiply(HUNDRED).divide(revenue, 2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;
        model.addAttribute("revenue", revenue);
        model.addAttribute("cogs", cogs);
        model.addAttribute("grossProfit", grossProfit);
        model.addAttribute("grossMarginPct", grossMarginPct);
        model.addAttribute("invoiceCount", invoiceCount);

        // ---------------- KPI 2: Overdue AR > 30 Hari ----------------
        LocalDate overdueCutoff = end.minusDays(30);
        BigDecimal overdueAr = BigDecimal.ZERO;
        long overdueCount = 0;
        List<Map<String, Object>> topOverdueCustomers = new ArrayList<>();
        try {
            Object[] ar = (Object[]) em.createNativeQuery("""
                    SELECT COALESCE(SUM(h.total_amount - COALESCE(h.paid_amount, 0)), 0) AS outstanding,
                           COUNT(*) AS invoice_count
                    FROM sal.sales_invoice_hdr h
                    WHERE h.tenant_id = :tenantId
                      AND h.company_id = :companyId
                      AND UPPER(TRIM(h.status)) = 'POSTED'
                      AND (h.total_amount - COALESCE(h.paid_amount, 0)) > 0
                      AND h.due_date < :overdueCutoff
                    """)
                    .setParameter("tenantId", tenantId)
                    .setParameter("companyId", companyId)
                    .setParameter("overdueCutoff", overdueCutoff)
                    .getSingleResult();
            overdueAr = bd(ar[0]);
            overdueCount = lg(ar[1]);

            List<Object[]> rows = em.createNativeQuery("""
                    SELECT c.name AS customer_name,
                           COUNT(*) AS invoice_count,
                           SUM(h.total_amount - COALESCE(h.paid_amount, 0)) AS outstanding,
                           MIN(h.due_date) AS oldest_due_date
                    FROM sal.sales_invoice_hdr h
                    JOIN md.customer c ON c.id = h.customer_id
                     AND c.tenant_id = :tenantId
                     AND c.company_id = :companyId
                    WHERE h.tenant_id = :tenantId
                      AND h.company_id = :companyId
                      AND UPPER(TRIM(h.status)) = 'POSTED'
                      AND (h.total_amount - COALESCE(h.paid_amount, 0)) > 0
                      AND h.due_date < :overdueCutoff
                    GROUP BY c.name
                    ORDER BY outstanding DESC
                    LIMIT 5
                    """)
                    .setParameter("tenantId", tenantId)
                    .setParameter("companyId", companyId)
                    .setParameter("overdueCutoff", overdueCutoff)
                    .getResultList();
            for (Object[] r : rows) {
                LocalDate oldestDue = ld(r[3]);
                Map<String, Object> m = new HashMap<>();
                m.put("customerName", r[0] == null ? "-" : r[0].toString());
                m.put("invoiceCount", lg(r[1]));
                m.put("outstanding", bd(r[2]));
                m.put("oldestDueDate", oldestDue);
                m.put("daysOverdue", oldestDue == null ? 0L : ChronoUnit.DAYS.between(oldestDue, end));
                topOverdueCustomers.add(m);
            }
        } catch (Exception e) {
            warnings.add("KPI Overdue AR gagal dihitung: " + rootMessage(e));
        }
        model.addAttribute("overdueAr", overdueAr);
        model.addAttribute("overdueCount", overdueCount);
        model.addAttribute("topOverdueCustomers", topOverdueCustomers);

        // ---------------- KPI 3: Dead & Slow-Moving Stock > 90 Hari ----------------
        LocalDate deadStockCutoff = end.minusDays(90);
        BigDecimal deadStockValue = BigDecimal.ZERO;
        long deadStockItemCount = 0;
        List<Map<String, Object>> deadStockRows = new ArrayList<>();
        try {
            Object[] dead = (Object[]) em.createNativeQuery("""
                    SELECT COALESCE(SUM(v.value), 0) AS dead_value,
                           COUNT(*) AS item_count
                    FROM (
                        SELECT sb.item_id,
                               SUM(COALESCE(sb.total_value, sb.qty * COALESCE(sb.avg_cost, 0))) AS value
                        FROM inv.stock_balance sb
                        JOIN md.warehouse w ON w.id = sb.warehouse_id
                         AND w.tenant_id = :tenantId
                         AND w.company_id = :companyId
                        WHERE sb.tenant_id = :tenantId
                          AND sb.qty > 0
                          AND NOT EXISTS (
                              SELECT 1 FROM inv.stock_movement m
                              WHERE m.tenant_id = :tenantId
                                AND m.item_id = sb.item_id
                                AND m.direction = 'OUT'
                                AND m.movement_date >= :deadStockCutoff
                          )
                        GROUP BY sb.item_id
                    ) v
                    """)
                    .setParameter("tenantId", tenantId)
                    .setParameter("companyId", companyId)
                    .setParameter("deadStockCutoff", deadStockCutoff)
                    .getSingleResult();
            deadStockValue = bd(dead[0]);
            deadStockItemCount = lg(dead[1]);

            List<Object[]> rows = em.createNativeQuery("""
                    SELECT i.code,
                           i.name,
                           COALESCE(u.code, '-') AS uom_code,
                           SUM(sb.qty) AS qty,
                           SUM(COALESCE(sb.total_value, sb.qty * COALESCE(sb.avg_cost, 0))) AS value,
                           MAX(sb.last_updated) AS last_updated,
                           (SELECT MAX(m.movement_date)
                              FROM inv.stock_movement m
                             WHERE m.tenant_id = :tenantId
                               AND m.item_id = sb.item_id
                               AND m.direction = 'OUT') AS last_out_date
                    FROM inv.stock_balance sb
                    JOIN md.item i ON i.id = sb.item_id
                     AND i.tenant_id = :tenantId
                     AND i.company_id = :companyId
                    JOIN md.warehouse w ON w.id = sb.warehouse_id
                     AND w.tenant_id = :tenantId
                     AND w.company_id = :companyId
                    LEFT JOIN md.uom u ON u.id = i.base_uom_id
                    WHERE sb.tenant_id = :tenantId
                      AND sb.qty > 0
                      AND NOT EXISTS (
                          SELECT 1 FROM inv.stock_movement m2
                          WHERE m2.tenant_id = :tenantId
                            AND m2.item_id = sb.item_id
                            AND m2.direction = 'OUT'
                            AND m2.movement_date >= :deadStockCutoff
                      )
                    GROUP BY sb.item_id, i.code, i.name, u.code
                    ORDER BY value DESC
                    LIMIT 20
                    """)
                    .setParameter("tenantId", tenantId)
                    .setParameter("companyId", companyId)
                    .setParameter("deadStockCutoff", deadStockCutoff)
                    .getResultList();
            for (Object[] r : rows) {
                Map<String, Object> m = new HashMap<>();
                m.put("itemCode", r[0] == null ? "-" : r[0].toString());
                m.put("itemName", r[1] == null ? "-" : r[1].toString());
                m.put("uomCode", r[2] == null ? "-" : r[2].toString());
                m.put("qty", bd(r[3]));
                m.put("value", bd(r[4]));
                m.put("lastUpdated", ld(r[5]));
                m.put("lastOutDate", ld(r[6]));
                deadStockRows.add(m);
            }
        } catch (Exception e) {
            warnings.add("KPI Dead & Slow-Moving Stock gagal dihitung: " + rootMessage(e));
        }
        model.addAttribute("deadStockValue", deadStockValue);
        model.addAttribute("deadStockItemCount", deadStockItemCount);
        model.addAttribute("deadStockRows", deadStockRows);

        // ---------------- KPI 4: Purchasing Spend & Price Variance ----------------
        BigDecimal totalSpend = BigDecimal.ZERO;
        BigDecimal totalVariance = BigDecimal.ZERO;
        BigDecimal totalPoBase = BigDecimal.ZERO;
        List<Map<String, Object>> supplierSpendRows = new ArrayList<>();
        try {
            List<Object[]> rows = em.createNativeQuery("""
                    WITH po_grn AS (
                        SELECT DISTINCT ON (gd.header_id, gd.item_id)
                               gd.header_id,
                               gd.item_id,
                               pod.price AS po_price
                        FROM pur.grn_dtl gd
                        JOIN pur.purchase_order_dtl pod ON pod.id = gd.po_detail_id
                        ORDER BY gd.header_id, gd.item_id, gd.id
                    ),
                    po_latest AS (
                        SELECT DISTINCT ON (poh.supplier_id, pod.item_id)
                               poh.supplier_id,
                               pod.item_id,
                               pod.price AS po_price
                        FROM pur.purchase_order_hdr poh
                        JOIN pur.purchase_order_dtl pod ON pod.header_id = poh.id
                        WHERE poh.tenant_id = :tenantId
                          AND poh.company_id = :companyId
                          AND UPPER(TRIM(poh.status)) NOT IN ('DRAFT', 'VOID', 'CANCELLED', 'REJECTED')
                          AND poh.doc_date <= :toDate
                        ORDER BY poh.supplier_id, pod.item_id, poh.doc_date DESC, pod.id DESC
                    ),
                    variance AS (
                        SELECT ph.supplier_id,
                               SUM((pd.price - COALESCE(g.po_price, l.po_price)) * pd.qty) AS price_variance,
                               SUM(COALESCE(g.po_price, l.po_price) * pd.qty) AS po_base
                        FROM pur.purchase_invoice_hdr ph
                        JOIN pur.purchase_invoice_dtl pd ON pd.header_id = ph.id
                        LEFT JOIN po_grn g ON g.header_id = ph.grn_id AND g.item_id = pd.item_id
                        LEFT JOIN po_latest l ON l.supplier_id = ph.supplier_id AND l.item_id = pd.item_id
                        WHERE ph.tenant_id = :tenantId
                          AND ph.company_id = :companyId
                          AND UPPER(TRIM(ph.status)) = 'POSTED'
                          AND ph.invoice_date BETWEEN :fromDate AND :toDate
                          AND COALESCE(g.po_price, l.po_price) IS NOT NULL
                        GROUP BY ph.supplier_id
                    )
                    SELECT s.name,
                           COUNT(DISTINCT ph.id) AS invoice_count,
                           COALESCE(SUM(ph.total_amount - COALESCE(ph.tax_amount, 0)), 0) AS net_spend,
                           COALESCE(MAX(v.price_variance), 0) AS price_variance,
                           COALESCE(MAX(v.po_base), 0) AS po_base
                    FROM pur.purchase_invoice_hdr ph
                    JOIN md.supplier s ON s.id = ph.supplier_id
                     AND s.tenant_id = :tenantId
                     AND s.company_id = :companyId
                    LEFT JOIN variance v ON v.supplier_id = ph.supplier_id
                    WHERE ph.tenant_id = :tenantId
                      AND ph.company_id = :companyId
                      AND UPPER(TRIM(ph.status)) = 'POSTED'
                      AND ph.invoice_date BETWEEN :fromDate AND :toDate
                    GROUP BY s.id, s.name
                    ORDER BY net_spend DESC
                    """)
                    .setParameter("tenantId", tenantId)
                    .setParameter("companyId", companyId)
                    .setParameter("fromDate", start)
                    .setParameter("toDate", end)
                    .getResultList();
            for (Object[] r : rows) {
                BigDecimal spend = bd(r[2]);
                BigDecimal variance = bd(r[3]);
                BigDecimal poBase = bd(r[4]);
                Map<String, Object> m = new HashMap<>();
                m.put("supplierName", r[0] == null ? "-" : r[0].toString());
                m.put("invoiceCount", lg(r[1]));
                m.put("spend", spend);
                m.put("priceVariance", variance);
                m.put("poBase", poBase);
                m.put("variancePct", poBase.signum() > 0
                        ? variance.multiply(HUNDRED).divide(poBase, 2, RoundingMode.HALF_UP)
                        : BigDecimal.ZERO);
                supplierSpendRows.add(m);
                totalSpend = totalSpend.add(spend);
                totalVariance = totalVariance.add(variance);
                totalPoBase = totalPoBase.add(poBase);
            }
        } catch (Exception e) {
            warnings.add("KPI Purchasing Spend gagal dihitung: " + rootMessage(e));
        }
        BigDecimal variancePct = totalPoBase.signum() > 0
                ? totalVariance.multiply(HUNDRED).divide(totalPoBase, 2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;
        model.addAttribute("totalSpend", totalSpend);
        model.addAttribute("totalVariance", totalVariance);
        model.addAttribute("variancePct", variancePct);
        model.addAttribute("supplierSpendRows", supplierSpendRows);

        if (!warnings.isEmpty()) {
            model.addAttribute("warnings", warnings);
        }
        return "ui/reports/executive_analytics";
    }

    /** Default periode: awal bulan berjalan s.d. hari ini. */
    private LocalDate[] resolveRange(String fromDate, String toDate, Model model) {
        LocalDate today = LocalDate.now();
        LocalDate start = today.withDayOfMonth(1);
        LocalDate end = today;

        if (fromDate != null && !fromDate.isBlank()) {
            try {
                start = LocalDate.parse(fromDate.trim());
            } catch (DateTimeParseException e) {
                model.addAttribute("dateWarning", "Format fromDate tidak valid, memakai awal bulan berjalan.");
            }
        }
        if (toDate != null && !toDate.isBlank()) {
            try {
                end = LocalDate.parse(toDate.trim());
            } catch (DateTimeParseException e) {
                model.addAttribute("dateWarning", "Format toDate tidak valid, memakai tanggal hari ini.");
            }
        }
        if (end.isBefore(start)) {
            model.addAttribute("dateWarning", "Tanggal akhir lebih kecil dari tanggal awal; periode ditukar otomatis.");
            LocalDate tmp = start;
            start = end;
            end = tmp;
        }
        return new LocalDate[]{start, end};
    }

    private static BigDecimal bd(Object o) {
        return o == null ? BigDecimal.ZERO : new BigDecimal(o.toString());
    }

    private static long lg(Object o) {
        return o == null ? 0L : ((Number) o).longValue();
    }

    private static LocalDate ld(Object o) {
        if (o == null) return null;
        if (o instanceof java.sql.Date d) return d.toLocalDate();
        if (o instanceof java.sql.Timestamp t) return t.toLocalDateTime().toLocalDate();
        if (o instanceof LocalDate d) return d;
        return null;
    }

    private static String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null && t.getCause() != t) t = t.getCause();
        return t.getMessage() == null ? e.toString() : t.getMessage();
    }
}
