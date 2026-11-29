package id.analisakoe.core.service;

import id.analisakoe.context.ContextService;
import id.analisakoe.core.entity.NumberRange;
import id.analisakoe.core.repository.NumberRangeRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;

@Service
public class NumberRangeService {
    private final NumberRangeRepository repo;
    private final ContextService context;

    public NumberRangeService(NumberRangeRepository repo, ContextService context) {
        this.repo = repo;
        this.context = context;
    }

    /** Nomor untuk company aktif dan tanggal dokumen hari ini. */
    @Transactional
    public String generate(String docType, String prefix) {
        return generate(docType, prefix, LocalDate.now(), context.tenantId(), context.companyId());
    }

    /**
     * Nomor dokumen per tenant + company + periode dokumen.
     * Memakai PESSIMISTIC_WRITE agar tidak ada duplikat saat transaksi konkuren.
     */
    @Transactional
    public String generate(String docType, String prefix, LocalDate documentDate,
                           Long tenantId, Long companyId) {
        String period = YearMonth.from(documentDate).format(DateTimeFormatter.ofPattern("yyyyMM"));

        NumberRange nr = repo.findForUpdate(tenantId, companyId, docType, period)
            .orElseGet(() -> repo.save(new NumberRange(tenantId, companyId, docType, prefix, period, 0)));

        nr.setCurrentNumber(nr.getCurrentNumber() + 1);
        repo.save(nr);

        String year = period.substring(0, 4);
        String month = period.substring(4, 6);
        return String.format("%s/%s/%s/%04d", prefix, year, month, nr.getCurrentNumber());
    }
}