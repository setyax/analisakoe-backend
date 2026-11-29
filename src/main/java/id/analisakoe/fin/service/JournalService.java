package id.analisakoe.fin.service;

import id.analisakoe.context.ContextService;
import org.springframework.beans.factory.annotation.Autowired;
import id.analisakoe.core.service.NumberRangeService;

import id.analisakoe.common.BusinessException;
import id.analisakoe.fin.entity.ChartOfAccount;
import id.analisakoe.fin.entity.JournalDtl;
import id.analisakoe.fin.entity.JournalHdr;
import id.analisakoe.fin.repository.ChartOfAccountRepository;
import id.analisakoe.fin.repository.JournalRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@Service
public class JournalService {

    @Autowired
    private ContextService context;

    @Autowired
    private NumberRangeService numberRangeService;
    private final JournalRepository repo;
    private final ChartOfAccountRepository coaRepo;
    private final FiscalPeriodGuardService fiscalPeriodGuard;

    public JournalService(JournalRepository repo, ChartOfAccountRepository coaRepo, FiscalPeriodGuardService fiscalPeriodGuard)  {
        this.repo = repo; this.coaRepo = coaRepo; this.fiscalPeriodGuard = fiscalPeriodGuard;
    }

    // Menggunakan String accountCode (misal "4101", "1201") bukan Long ID
    public record JournalLine(String accountCode, BigDecimal debit, BigDecimal credit, String description) {}

    @Transactional
    public void createJournal(LocalDate date, String type, String remarks, List<JournalLine> lines) {
        createJournal(context.tenantId(), context.companyId(), date, type, remarks, lines);
    }

    /** Versi eksplisit: jurnal mengikuti company dokumen asal. */
    @Transactional
    public void createJournal(Long tenantId, Long companyId, LocalDate date, String type, String remarks, List<JournalLine> lines) {
        createJournal(tenantId, companyId, date, type, remarks, null, null, lines);
    }

    /** Versi dengan referensi dokumen asal (dipakai untuk reversal/void yang andal). */
    @Transactional
    public void createJournal(Long tenantId, Long companyId, LocalDate date, String type, String remarks,
                              String refType, Long refId, List<JournalLine> lines) {
        fiscalPeriodGuard.assertOpen(tenantId, companyId, date, "JOURNAL/" + type, null);
        validateLines(lines);

        JournalHdr hdr = new JournalHdr();
        hdr.setTenantId(tenantId); hdr.setCompanyId(companyId);
        hdr.setDocNo(numberRangeService.generate("JOURNAL/" + type, "JV", date, tenantId, companyId));
        hdr.setDocDate(date); hdr.setJournalType(type); hdr.setRemarks(remarks);
        hdr.setRefType(refType); hdr.setRefId(refId);
        hdr.setStatus("POSTED");

        BigDecimal totalDebit = BigDecimal.ZERO;
        BigDecimal totalCredit = BigDecimal.ZERO;

        for (var l : lines) {
            // COA harus aktif, bukan header, dan milik tenant/company yang sama.
            ChartOfAccount coa = coaRepo
                .findByTenantIdAndCompanyIdAndCodeAndStatusAndIsHeaderFalse(tenantId, companyId, l.accountCode(), "ACTIVE")
                .orElseThrow(() -> new BusinessException("Akun COA " + l.accountCode()
                    + " tidak ditemukan/aktif untuk company " + companyId + "."));

            JournalDtl d = new JournalDtl();
            d.setAccountId(coa.getId());
            d.setDebit(l.debit() != null ? l.debit() : BigDecimal.ZERO);
            d.setCredit(l.credit() != null ? l.credit() : BigDecimal.ZERO);
            d.setDescription(l.description());
            hdr.addDetail(d);

            totalDebit = totalDebit.add(d.getDebit());
            totalCredit = totalCredit.add(d.getCredit());
        }

        if (totalDebit.compareTo(totalCredit) != 0) {
            throw new BusinessException("Jurnal tidak seimbang! Total Debit: " + totalDebit + " != Total Kredit: " + totalCredit);
        }

        repo.save(hdr);
    }

    private void validateLines(List<JournalLine> lines) {
        if (lines == null || lines.size() < 2)
            throw new BusinessException("Jurnal minimal harus memiliki 2 baris (debit dan kredit).");

        BigDecimal totalDebit = BigDecimal.ZERO;
        BigDecimal totalCredit = BigDecimal.ZERO;
        for (JournalLine l : lines) {
            if (l == null || l.accountCode() == null || l.accountCode().isBlank())
                throw new BusinessException("Kode akun jurnal tidak boleh kosong.");
            BigDecimal debit = l.debit() != null ? l.debit() : BigDecimal.ZERO;
            BigDecimal credit = l.credit() != null ? l.credit() : BigDecimal.ZERO;
            if (debit.signum() < 0 || credit.signum() < 0)
                throw new BusinessException("Nominal jurnal tidak boleh negatif: " + l.accountCode());
            boolean debitKosong = debit.signum() == 0;
            boolean kreditKosong = credit.signum() == 0;
            if (debitKosong == kreditKosong)
                throw new BusinessException("Setiap baris jurnal harus memiliki debit atau kredit saja: " + l.accountCode());
            totalDebit = totalDebit.add(debit);
            totalCredit = totalCredit.add(credit);
        }
        if (totalDebit.compareTo(totalCredit) != 0)
            throw new BusinessException("Jurnal tidak seimbang! Total Debit: " + totalDebit + " != Total Kredit: " + totalCredit);
        if (totalDebit.signum() <= 0)
            throw new BusinessException("Total jurnal harus lebih dari nol.");
    }

    /** Hapus jurnal milik tenant/company tertentu (untuk unpost). Selalu gunakan overload ini. */
    @Transactional
    public int deleteByTypeAndRemarks(Long tenantId, Long companyId, String type, String remarks) {
        List<JournalHdr> list = repo.findByScopedTypeAndRemarks(tenantId, companyId, type, remarks);
        if (list.isEmpty()) return 0;
        repo.deleteAll(list);
        return list.size();
    }
}