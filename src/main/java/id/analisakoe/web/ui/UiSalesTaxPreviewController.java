package id.analisakoe.web.ui;

import id.analisakoe.pur.service.PriceDeterminationService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Preview pajak read-only untuk form sales.
 *
 * Endpoint ini sengaja GET: tidak mengubah data, tetap lewat session/
 * SessionInterceptor, dan tidak perlu pendaftaran write permission.
 * Semua angka dikembalikan sebagai string supaya presisi BigDecimal tidak
 * rusak di sisi browser.
 */
@RestController
@RequestMapping("/ui/sales/tax")
public class UiSalesTaxPreviewController {

    private static final int MAX_LINES = 200;

    private final PriceDeterminationService priceDetermination;

    public UiSalesTaxPreviewController(PriceDeterminationService priceDetermination) {
        this.priceDetermination = priceDetermination;
    }

    @GetMapping("/preview")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> preview(
            @RequestParam String taxType,
            @RequestParam("amounts") List<String> amounts,
            @RequestParam(required = false) String taxRate) {
        if (amounts == null || amounts.isEmpty()) {
            return badRequest("Minimal satu nominal diperlukan.");
        }
        if (amounts.size() > MAX_LINES) {
            return badRequest("Maksimal " + MAX_LINES + " baris per preview.");
        }

        try {
            BigDecimal rate = parse(taxRate);
            String mode = taxType == null ? "NO_TAX" : taxType.trim().toUpperCase();

            List<Object> lines = new ArrayList<>();
            BigDecimal sumAmount = BigDecimal.ZERO;
            BigDecimal sumDpp = BigDecimal.ZERO;
            BigDecimal sumTax = BigDecimal.ZERO;
            BigDecimal sumTotal = BigDecimal.ZERO;

            for (int i = 0; i < amounts.size(); i++) {
                BigDecimal amount = parse(amounts.get(i));
                var result = priceDetermination.calculateSales(amount, rate, mode);

                Map<String, Object> line = new LinkedHashMap<>();
                line.put("index", i);
                line.put("amount", plain(result.price()));
                line.put("dpp", plain(result.dpp()));
                line.put("tax", plain(result.taxAmount()));
                line.put("total", plain(result.lineTotal()));
                lines.add(line);

                sumAmount = sumAmount.add(result.price());
                sumDpp = sumDpp.add(result.dpp());
                sumTax = sumTax.add(result.taxAmount());
                sumTotal = sumTotal.add(result.lineTotal());
            }

            BigDecimal effectiveRate = effectiveRate(mode, rate);
            Map<String, Object> totals = new LinkedHashMap<>();
            totals.put("amount", plain(sumAmount));
            totals.put("dpp", plain(sumDpp));
            totals.put("tax", plain(sumTax));
            totals.put("total", plain(sumTotal));

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("ok", true);
            body.put("source", "SERVER");
            body.put("taxType", mode);
            body.put("taxRate", plain(effectiveRate));
            body.put("lines", lines);
            body.put("totals", totals);
            return ResponseEntity.ok(body);
        } catch (NumberFormatException e) {
            return badRequest("Nominal atau tarif pajak tidak valid.");
        }
    }

    private BigDecimal effectiveRate(String mode, BigDecimal rate) {
        if ("NO_TAX".equals(mode) && rate == null) return BigDecimal.ZERO;
        return rate == null ? PriceDeterminationService.DEFAULT_TAX_RATE : rate;
    }

    private BigDecimal parse(String raw) {
        if (raw == null || raw.isBlank()) return null;
        return new BigDecimal(raw.trim().replace(',', '.'));
    }

    private String plain(BigDecimal value) {
        return value == null ? "0.00" : value.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString();
    }

    private ResponseEntity<Map<String, Object>> badRequest(String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", false);
        body.put("message", message);
        return ResponseEntity.badRequest().body(body);
    }
}
