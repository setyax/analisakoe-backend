package id.analisakoe.web.ui;

import id.analisakoe.context.ContextService;
import id.analisakoe.core.menu.MenuService;
import id.analisakoe.fin.service.AnomalyDetectionService;
import jakarta.servlet.http.HttpSession;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.List;
import java.util.Map;

@Controller
@RequestMapping("/ui/finance/anomalies")
public class UiAnomalyController {

    private final AnomalyDetectionService anomalyService;
    private final MenuService menuService;
    private final ContextService context;

    public UiAnomalyController(AnomalyDetectionService anomalyService, MenuService menuService,
                               ContextService context) {
        this.anomalyService = anomalyService;
        this.menuService = menuService;
        this.context = context;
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

        // Riwayat resolusi (temuan RESOLVED/FALSE_POSITIVE disembunyikan dari daftar aktif)
        model.addAttribute("resolutions", anomalyService.listResolved(
            context.tenantId(), context.companyId()));
        return "ui/finance/anomalies";
    }

    /** Tandai temuan sebagai RESOLVED / FALSE_POSITIVE (Audit Resolution). */
    @PostMapping("/resolve")
    public String resolve(@RequestParam String ruleCode,
                          @RequestParam String docType,
                          @RequestParam Long docId,
                          @RequestParam(required = false) String docNo,
                          @RequestParam String status,
                          @RequestParam(required = false) String note,
                          HttpSession session, RedirectAttributes ra) {
        SessionUser user = (SessionUser) session.getAttribute(SessionInterceptor.SESSION_USER);
        try {
            anomalyService.resolveFinding(context.tenantId(), context.companyId(),
                user != null ? user.getId() : null,
                ruleCode, docType, docId, docNo, status,
                (note == null || note.isBlank()) ? null : note.trim());
            ra.addFlashAttribute("success", "Temuan " + (docNo != null && !docNo.isBlank() ? docNo : ("#" + docId))
                + " ditandai " + status + ".");
        } catch (Exception e) {
            Throwable c = e;
            while (c.getCause() != null) c = c.getCause();
            ra.addFlashAttribute("error", "Gagal menyimpan resolusi: " + c.getMessage());
        }
        return "redirect:/ui/finance/anomalies";
    }

    /**
     * AI Audit Assistant: panduan perbaikan langkah demi langkah.
     * Menggunakan LLM bila app.ai.api-key dikonfigurasi, fallback rule-based SAP/PSAK.
     */
    @PostMapping("/ai-guide")
    @ResponseBody
    public Map<String, String> aiGuide(@RequestParam String ruleCode,
                                       @RequestParam String docType,
                                       @RequestParam(required = false) String docNo,
                                       @RequestParam(required = false) String message) {
        try {
            AnomalyDetectionService.GuideResult res = anomalyService.buildGuide(ruleCode, docType,
                docNo == null ? "" : docNo, message == null ? "" : message);
            return Map.of("guide", res.guide(), "source", res.source());
        } catch (Exception e) {
            return Map.of("guide", "Gagal menghasilkan panduan: " + e.getMessage()
                + "\nSilakan coba lagi atau ikuti prosedur audit SAP manual.", "source", "ERROR");
        }
    }
}
