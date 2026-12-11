package id.analisakoe.fin.service;

import id.analisakoe.common.BusinessException;
import id.analisakoe.context.ContextService;
import id.analisakoe.fin.entity.Investment;
import id.analisakoe.fin.repository.InvestmentRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@Service
public class InvestmentRevaluationService {
    private final InvestmentRepository repo;
    private final JournalService journalService;
    private final ContextService context;
    private final AccountDeterminationService accDet;

    public InvestmentRevaluationService(InvestmentRepository repo, JournalService journalService,
                                        ContextService context, AccountDeterminationService accDet) {
        this.repo = repo; this.journalService = journalService; this.context = context; this.accDet = accDet;
    }

    @Transactional
    public void revaluate(Long investmentId, BigDecimal newFairValue, LocalDate revalDate) {
        if (newFairValue == null || newFairValue.signum() < 0) {
            throw new BusinessException("Nilai wajar baru tidak valid.");
        }
        if (revalDate == null) {
            throw new BusinessException("Tanggal revaluasi wajib.");
        }
        // Mode strict: investasi harus milik tenant + company aktif.
        Investment inv = repo.findByIdAndTenantIdAndCompanyId(
                investmentId, context.tenantId(), context.companyId())
            .orElseThrow(() -> new BusinessException("Investasi tidak ditemukan pada company aktif."));
        
        BigDecimal bookValue = inv.getBookValue();
        BigDecimal difference = newFairValue.subtract(bookValue);

        if (difference.compareTo(BigDecimal.ZERO) == 0) {
            throw new BusinessException("Nilai wajar baru sama dengan nilai tercatat. Tidak ada jurnal yang dibuat.");
        }

        // LOGIKA PSAK 113 - FVTPL
        if (difference.compareTo(BigDecimal.ZERO) > 0) {
            // UNTUNG (GAIN): Nilai Wajar > Book Value
            // Jurnal: Debit Investasi (1104), Kredit Keuntungan Selisih FV (8101)
            journalService.createJournal(inv.getTenantId(), inv.getCompanyId(), revalDate, "FVTPL_GAIN", "Revaluasi Investasi " + inv.getCode(), List.of(
                new JournalService.JournalLine(
                    accDet.resolveAccountCode(inv.getTenantId(), inv.getCompanyId(), "FVTPL_GAIN", "INVESTMENT"),
                    difference, BigDecimal.ZERO, "Penambahan Nilai Investasi"),
                new JournalService.JournalLine(
                    accDet.resolveAccountCode(inv.getTenantId(), inv.getCompanyId(), "FVTPL_GAIN", "FV_GAIN"),
                    BigDecimal.ZERO, difference, "Keuntungan Selisih Nilai Wajar")
            ));
        } else {
            // RUGI (LOSS): Nilai Wajar < Book Value
            // Jurnal: Debit Kerugian Selisih FV (8102), Kredit Investasi (1104)
            BigDecimal lossAmount = difference.abs();
            journalService.createJournal(inv.getTenantId(), inv.getCompanyId(), revalDate, "FVTPL_LOSS", "Revaluasi Investasi " + inv.getCode(), List.of(
                new JournalService.JournalLine(
                    accDet.resolveAccountCode(inv.getTenantId(), inv.getCompanyId(), "FVTPL_LOSS", "FV_LOSS"),
                    lossAmount, BigDecimal.ZERO, "Kerugian Selisih Nilai Wajar"),
                new JournalService.JournalLine(
                    accDet.resolveAccountCode(inv.getTenantId(), inv.getCompanyId(), "FVTPL_LOSS", "INVESTMENT"),
                    BigDecimal.ZERO, lossAmount, "Penurunan Nilai Investasi")
            ));
        }

        // Update Nilai di Master Investasi
        inv.setBookValue(newFairValue);
        inv.setLastFairValue(newFairValue);
        repo.save(inv);
    }
}