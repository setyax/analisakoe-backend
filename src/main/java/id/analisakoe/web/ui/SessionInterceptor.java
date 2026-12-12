package id.analisakoe.web.ui;
import id.analisakoe.web.ui.SessionInterceptor;
import id.analisakoe.web.ui.SessionUser;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.web.servlet.HandlerInterceptor;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

public class SessionInterceptor implements HandlerInterceptor {

    public static final String SESSION_USER = "user";

    /** Otorisasi server-side untuk mutasi UI. Urutan penting: prefix lebih spesifik didahulukan. */
    private static final Map<String, String> WRITE_PERMISSIONS = new LinkedHashMap<>();
    static {
        WRITE_PERMISSIONS.put("/ui/purchasing/rfq/approval-matrix", "pur.po.write");
        WRITE_PERMISSIONS.put("/ui/purchasing/invoices", "pur.inv.write");
        WRITE_PERMISSIONS.put("/ui/purchasing/returns", "pur.return.write");
        WRITE_PERMISSIONS.put("/ui/purchasing/grn", "pur.grn.write");
        WRITE_PERMISSIONS.put("/ui/purchasing/price-list", "pur.po.write");
        WRITE_PERMISSIONS.put("/ui/purchasing/three-way-match", "pur.inv.write");
        WRITE_PERMISSIONS.put("/ui/purchasing", "pur.po.write");
        WRITE_PERMISSIONS.put("/ui/sales/invoices", "sal.inv.write");
        WRITE_PERMISSIONS.put("/ui/sales/returns", "sal.return.write");
        WRITE_PERMISSIONS.put("/ui/sales/orders", "sal.so.write");
        WRITE_PERMISSIONS.put("/ui/sales/delivery", "sal.do.write");
        WRITE_PERMISSIONS.put("/ui/sales/quotations", "sal.so.write");
        WRITE_PERMISSIONS.put("/ui/finance/ap-payments", "fin.ap.write");
        WRITE_PERMISSIONS.put("/ui/finance/receipts", "fin.ar.write");
        WRITE_PERMISSIONS.put("/ui/finance/journals", "fin.journal.write");
        WRITE_PERMISSIONS.put("/ui/finance/expenses", "fin.cashbank.write");
        WRITE_PERMISSIONS.put("/ui/finance/assets", "fin.cashbank.write");
        WRITE_PERMISSIONS.put("/ui/finance/notes", "fin.cashbank.write");
        WRITE_PERMISSIONS.put("/ui/finance/investments", "fin.investment.write");
        WRITE_PERMISSIONS.put("/ui/hr/cash-advance", "hr.cashadvance.write");
        WRITE_PERMISSIONS.put("/ui/hr/employee-requests", "hr.employee_request.write");
        WRITE_PERMISSIONS.put("/ui/hr/employees", "core.user.write");
        WRITE_PERMISSIONS.put("/ui/inventory", "inv.trx.write");
        WRITE_PERMISSIONS.put("/ui/customers", "md.customer.write");
        WRITE_PERMISSIONS.put("/ui/suppliers", "md.supplier.write");
        WRITE_PERMISSIONS.put("/ui/items", "md.item.write");
        WRITE_PERMISSIONS.put("/ui/master/item-price", "md.item.write");
        WRITE_PERMISSIONS.put("/ui/master/item-categories", "md.item.write");
        WRITE_PERMISSIONS.put("/ui/coa", "fin.coa.write");
        WRITE_PERMISSIONS.put("/ui/finance/account-determination", "fin.accdet.write");
        WRITE_PERMISSIONS.put("/ui/tax/coretax", "tax.coretax.submit");
        WRITE_PERMISSIONS.put("/ui/admin/company-copy-wizard", "admin.company.write");
        WRITE_PERMISSIONS.put("/ui/exchange-rates", "md.xrate.write");
        WRITE_PERMISSIONS.put("/ui/users", "core.user.write");
        WRITE_PERMISSIONS.put("/ui/roles", "core.role.write");
        WRITE_PERMISSIONS.put("/ui/master/companies", "core.user.write");
        WRITE_PERMISSIONS.put("/ui", null); // login / switch-company: akses awal, tidak butuh izin tambahan
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        HttpSession session = request.getSession(false);
        SessionUser user = session == null ? null : (SessionUser) session.getAttribute(SESSION_USER);

        if (user == null) {
            // HTMX request: gunakan HX-Redirect agar browser client redirect
            if ("true".equalsIgnoreCase(request.getHeader("HX-Request"))) {
                response.setHeader("HX-Redirect", request.getContextPath() + "/ui/login");
                response.setStatus(200);
                return false;
            }
            // Redirect biasa
            String redirect = request.getRequestURI();
            if (request.getQueryString() != null) {
                redirect += "?" + request.getQueryString();
            }

            // AUTO-FIX: strip context-path dari redirect (mencegah /api/api/)
            String ctxPath = request.getContextPath();
            if (ctxPath != null && !ctxPath.isEmpty() && redirect.startsWith(ctxPath)) {
                redirect = redirect.substring(ctxPath.length());
            }
            if (!redirect.startsWith("/")) {
                redirect = "/" + redirect;
            }

            String encoded = URLEncoder.encode(redirect, StandardCharsets.UTF_8);
            response.sendRedirect(request.getContextPath() + "/ui/login?redirect=" + encoded);
            return false;
        }

        // Info akses dipakai template untuk menyembunyikan/menonaktifkan tombol mutasi.
        // Otorisasi tetap dijalankan server-side di bawah (tidak hanya mengandalkan UI).
        String ctx = request.getContextPath() == null ? "" : request.getContextPath();
        String uiPath = request.getRequestURI();
        if (!ctx.isEmpty() && uiPath.startsWith(ctx)) {
            uiPath = uiPath.substring(ctx.length());
        }
        boolean demoUser = user.getRoles() != null && user.getRoles().contains("DEMO");
        request.setAttribute("uiReadOnly", demoUser);
        request.setAttribute("uiCanWrite", !demoUser && canWriteUi(uiPath, user));

        // Akun demo bersifat read-only: semua mutasi via UI ditolak.
        String method = request.getMethod();
        boolean readOnly = "GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method)
                || "OPTIONS".equalsIgnoreCase(method);
        if (user.getRoles() != null && user.getRoles().contains("DEMO") && !readOnly) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN,
                    "Akun demo hanya bisa melihat data (read-only).");
            return false;
        }

        // Otorisasi permission server-side (tidak hanya menyembunyikan menu di UI).
        if (!readOnly && request.getRequestURI().startsWith("/ui/")) {
            String path = request.getRequestURI().substring(request.getContextPath().length());
            String required = null;
            boolean matched = false;
            for (Map.Entry<String, String> e : WRITE_PERMISSIONS.entrySet()) {
                if (path.startsWith(e.getKey())) {
                    required = e.getValue();
                    matched = true;
                    break;
                }
            }
            boolean admin = user.getRoles() != null && user.getRoles().contains("ADMIN");
            if (matched && required != null && !admin && !user.hasPermission(required)) {
                response.sendError(HttpServletResponse.SC_FORBIDDEN,
                        "Akses ditolak. Dibutuhkan permission: " + required);
                return false;
            }
        }
        return true;
    }

    /** Permission write untuk path UI; null berarti halaman tanpa izin tambahan. */
    private static String requiredPermission(String path) {
        for (Map.Entry<String, String> e : WRITE_PERMISSIONS.entrySet()) {
            if (path.startsWith(e.getKey())) {
                return e.getValue();
            }
        }
        return null;
    }

    private static boolean canWriteUi(String path, SessionUser user) {
        String required = requiredPermission(path);
        if (required == null) {
            return true;
        }
        boolean admin = user.getRoles() != null && user.getRoles().contains("ADMIN");
        return admin || user.hasPermission(required);
    }
}