package id.analisakoe.web.ui;

import id.analisakoe.core.menu.MenuService;
import jakarta.servlet.http.HttpSession;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

/**
 * Help, Business Process Flow & Anomaly Guide.
 * Halaman bacaan (read-only) untuk staf operasional & akuntan.
 */
@Controller
@RequestMapping("/ui/help")
public class UiHelpController {

    private final MenuService menuService;

    public UiHelpController(MenuService menuService) {
        this.menuService = menuService;
    }

    /** Alur Proses & Roadmap ERP: P2P, O2C & Coretax, Inventory & Costing, Setup Perusahaan Baru. */
    @GetMapping("/process-flow")
    public String processFlow(HttpSession session, Model model) {
        SessionUser user = (SessionUser) session.getAttribute(SessionInterceptor.SESSION_USER);
        model.addAttribute("user", user);
        model.addAttribute("pageTitle", "Alur Proses & Roadmap");
        model.addAttribute("menus", menuService.buildTreeForUser(user.getPermissions()));
        return "ui/help/process_flow";
    }

    /** Panduan Penanganan & Pencegahan Anomali (referensi semua kode AnomalyDetectionService). */
    @GetMapping("/anomaly-guide")
    public String anomalyGuide(HttpSession session, Model model) {
        SessionUser user = (SessionUser) session.getAttribute(SessionInterceptor.SESSION_USER);
        model.addAttribute("user", user);
        model.addAttribute("pageTitle", "Panduan Anomali");
        model.addAttribute("menus", menuService.buildTreeForUser(user.getPermissions()));
        return "ui/help/anomaly_guide";
    }
}
