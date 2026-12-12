package id.analisakoe.web.ui;

import id.analisakoe.context.ContextService;
import id.analisakoe.core.menu.MenuService;
import id.analisakoe.sal.entity.SalesInvoiceHdr;
import id.analisakoe.sal.repository.SalesInvoiceRepository;
import id.analisakoe.tax.coretax.CoretaxSubmissionService;
import id.analisakoe.tax.coretax.CoretaxXmlGeneratorService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * UI Coretax XML & PJAP (e-Faktur): daftar Sales Invoice POSTED milik
 * tenant & company aktif beserta status pengiriman terakhir (sys.coretax_log),
 * preview XML Coretax, dan submit e-Faktur ke PJAP.
 */
@Controller
@RequestMapping("/ui/tax/coretax")
public class UiCoretaxController {

    @Autowired
    private ContextService context;

    @PersistenceContext
    private EntityManager em;

    private final MenuService menuService;
    private final SalesInvoiceRepository invRepo;
    private final CoretaxXmlGeneratorService xmlGen;
    private final CoretaxSubmissionService submissionService;

    public UiCoretaxController(MenuService menuService,
                               SalesInvoiceRepository invRepo,
                               CoretaxXmlGeneratorService xmlGen,
                               CoretaxSubmissionService submissionService) {
        this.menuService = menuService;
        this.invRepo = invRepo;
        this.xmlGen = xmlGen;
        this.submissionService = submissionService;
    }

    @GetMapping
    public String list(HttpSession session, Model model) {
        SessionUser user = (SessionUser) session.getAttribute(SessionInterceptor.SESSION_USER);
        Long tenantId = context.tenantId();
        Long compId = context.companyId();

        model.addAttribute("user", user);
        model.addAttribute("pageTitle", "Coretax e-Faktur");
        model.addAttribute("menus", menuService.buildTreeForUser(user.getPermissions()));

        // Invoice POSTED milik tenant/company aktif + status pengiriman terakhir dari sys.coretax_log
        model.addAttribute("items", em.createNativeQuery("""
                SELECT i.id, i.doc_no, TO_CHAR(i.doc_date,'DD-MM-YYYY'), c.name, i.total_amount, i.tax_amount,
                       COALESCE(i.coretax_status,'PENDING'), i.nsfp, i.coretax_message,
                       lg.status, lg.created_at, lg.response_payload
                FROM sal.sales_invoice_hdr i
                LEFT JOIN md.customer c ON c.tenant_id = i.tenant_id AND c.company_id = i.company_id
                       AND c.id = i.customer_id
                LEFT JOIN LATERAL (
                    SELECT l.status, l.created_at, l.response_payload
                    FROM sys.coretax_log l
                    WHERE l.invoice_id = i.id
                    ORDER BY l.created_at DESC, l.id DESC
                    LIMIT 1
                ) lg ON TRUE
                WHERE i.tenant_id = :tenantId AND i.company_id = :compId
                  AND i.status = 'POSTED'
                ORDER BY i.doc_date DESC, i.id DESC
                """)
            .setParameter("tenantId", tenantId)
            .setParameter("compId", compId)
            .getResultList());

        return "ui/tax/coretax";
    }

    /** Preview / unduh XML Coretax untuk satu invoice POSTED. */
    @GetMapping("/xml/{invoiceId}")
    public ResponseEntity<String> xml(@PathVariable Long invoiceId) {
        SalesInvoiceHdr inv = loadOwnedPostedInvoice(invoiceId);
        String xml = xmlGen.generate(inv);
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION,
                    "inline; filename=\"coretax-" + inv.getDocNo() + ".xml\"")
            .contentType(MediaType.APPLICATION_XML)
            .body(xml);
    }

    /** Kirim e-Faktur ke PJAP via CoretaxSubmissionService. */
    @Transactional
    @PostMapping("/submit/{invoiceId}")
    public String submit(@PathVariable Long invoiceId, RedirectAttributes ra) {
        try {
            // Pastikan invoice milik tenant/company aktif sebelum submit
            loadOwnedPostedInvoice(invoiceId);
            submissionService.submit(invoiceId);
            ra.addFlashAttribute("success", "e-Faktur berhasil dikirim ke PJAP/Coretax.");
        } catch (Exception e) {
            Throwable c = e;
            while (c.getCause() != null) c = c.getCause();
            ra.addFlashAttribute("error", "Gagal submit e-Faktur: " + c.getMessage());
        }
        return "redirect:/ui/tax/coretax";
    }

    private SalesInvoiceHdr loadOwnedPostedInvoice(Long invoiceId) {
        SalesInvoiceHdr inv = invRepo.findById(invoiceId)
            .orElseThrow(() -> new IllegalArgumentException("Invoice tidak ditemukan."));
        if (!context.tenantId().equals(inv.getTenantId())
                || !context.companyId().equals(inv.getCompanyId())) {
            throw new IllegalArgumentException("Invoice bukan milik perusahaan aktif.");
        }
        if (!"POSTED".equals(inv.getStatus())) {
            throw new IllegalArgumentException("Invoice harus berstatus POSTED.");
        }
        return inv;
    }
}
