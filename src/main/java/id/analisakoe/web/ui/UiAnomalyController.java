package id.analisakoe.web.ui;

import id.analisakoe.core.menu.MenuService;
import id.analisakoe.fin.service.AnomalyDetectionService;
import jakarta.servlet.http.HttpSession;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.util.List;

@Controller
@RequestMapping("/ui/finance/anomalies")
public class UiAnomalyController {

    private final AnomalyDetectionService anomalyService;
    private final MenuService menuService;

    public UiAnomalyController(AnomalyDetectionService anomalyService, MenuService menuService) {
        this.anomalyService = anomalyService;
        this.menuService = menuService;
    }

    @GetMapping
    public String page(HttpSession session, Model model) {
        SessionUser user = (SessionUser) session.getAttribute(SessionInterceptor.SESSION_USER);
        model.addAttribute("user", user);
        model.addAttribute("pageTitle", "Anomali Data (Read-Only)");
        model.addAttribute("menus", menuService.buildTreeForUser(user.getPermissions()));

        List<AnomalyDetectionService.Section> sections = anomalyService.detectAll();
        int total = sections.stream().mapToInt(s -> s.findings().size()).sum();
        long critical = sections.stream().flatMap(s -> s.findings().stream())
                .filter(f -> "CRITICAL".equals(f.severity())).count();
        long high = sections.stream().flatMap(s -> s.findings().stream())
                .filter(f -> "HIGH".equals(f.severity())).count();
        model.addAttribute("sections", sections);
        model.addAttribute("totalFindings", total);
        model.addAttribute("criticalCount", critical);
        model.addAttribute("highCount", high);
        return "ui/finance/anomalies";
    }
}
