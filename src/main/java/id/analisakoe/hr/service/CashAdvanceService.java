package id.analisakoe.hr.service;

import id.analisakoe.context.ContextService;
import org.springframework.beans.factory.annotation.Autowired;

import id.analisakoe.common.BusinessException;
import id.analisakoe.core.service.NumberRangeService;
import id.analisakoe.fin.entity.CashBankTrx;
import id.analisakoe.fin.repository.CashBankTrxRepository;
import id.analisakoe.fin.service.AccountDeterminationService;
import id.analisakoe.fin.service.JournalService;
import id.analisakoe.hr.entity.CashAdvance;
import id.analisakoe.hr.repository.CashAdvanceRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@Service
public class CashAdvanceService {

    @Autowired
    private ContextService context;
    @Autowired
    private NumberRangeService numberRangeService;
    private final CashAdvanceRepository repo;
    private final CashBankTrxRepository cashRepo;
    private final JournalService journalService;
    private final AccountDeterminationService accDet;

    public CashAdvanceService(CashAdvanceRepository repo, CashBankTrxRepository cashRepo,
                              JournalService journalService, AccountDeterminationService accDet) {
        this.repo = repo; this.cashRepo = cashRepo; this.journalService = journalService; this.accDet = accDet;
    }

    @Transactional
    // UBAH SIGNATURE METHOD MENJADI SEPERTI INI:
public void create(Long companyId, LocalDate docDate, Long employeeId, Long bankId, BigDecimal amount, String remarks) {
    
    // ... (kode pembuatan nomor dokumen / docNo) ...

    CashAdvance ca = new CashAdvance();
    ca.setTenantId(context.tenantId());
    ca.setCompanyId(companyId); // <-- TAMBAHKAN INI AGAR TERSIMPAN KE CABANG YANG BENAR
    ca.setDocNo(numberRangeService.generate("CASH_ADVANCE", "CA", docDate,
        context.tenantId(), companyId));
    ca.setDocDate(docDate);
    ca.setEmployeeId(employeeId);
    ca.setBankId(bankId);
    ca.setAmount(amount);
    ca.setRemarks(remarks);
    ca.setStatus("DRAFT");
    
    // ... (kode penyimpanan repo.save(ca) atau EntityManager) ...
    repo.save(ca);
}

    @Transactional
    public void post(Long id) {
        CashAdvance ca = repo.findByIdAndTenantIdAndCompanyId(id, context.tenantId(), context.companyId())
            .orElseThrow(() -> new BusinessException("Kas Bon tidak ditemukan pada company aktif."));
        if (!"DRAFT".equals(ca.getStatus())) throw new BusinessException("Hanya Kas Bon DRAFT yang bisa diposting.");

        // 1. Catat Kas Keluar
        CashBankTrx cash = new CashBankTrx();
        cash.setTenantId(context.tenantId()); cash.setCompanyId(context.companyId());
        cash.setDocNo(numberRangeService.generate("CASH_ADVANCE_CASH", "CB-CA",
            ca.getDocDate(), ca.getTenantId(), ca.getCompanyId()));
        cash.setDocDate(ca.getDocDate()); cash.setTrxType("OUT"); cash.setBankId(ca.getBankId());
        cash.setAmount(ca.getAmount()); cash.setRemarks("Pencairan Kas Bon: " + ca.getDocNo());
        cash.setStatus("POSTED");
        cashRepo.save(cash);

        // 2. Jurnal: Debit Piutang Karyawan, Kredit Bank
        journalService.createJournal(ca.getTenantId(), ca.getCompanyId(), ca.getDocDate(), "CASH_ADVANCE", "Pencairan Kas Bon " + ca.getDocNo(), List.of(
            new JournalService.JournalLine(
                accDet.resolveAccountCode(ca.getTenantId(), ca.getCompanyId(), "CASH_ADVANCE", "EMPLOYEE_RECEIVABLE"),
                ca.getAmount(), BigDecimal.ZERO, "Piutang Karyawan"),
            new JournalService.JournalLine(
                accDet.resolveAccountCode(ca.getTenantId(), ca.getCompanyId(), "CASH_ADVANCE", "BANK"),
                BigDecimal.ZERO, ca.getAmount(), "Kas/Bank")
        ));

        ca.setStatus("POSTED");
        repo.save(ca);
    }

    /** Batal cair: hapus jurnal & kas keluar, kembali ke DRAFT. */
    @Transactional
    public void unpost(Long id) {
        CashAdvance ca = repo.findByIdAndTenantIdAndCompanyId(id, context.tenantId(), context.companyId())
            .orElseThrow(() -> new BusinessException("Kas Bon tidak ditemukan pada company aktif."));
        if (!"POSTED".equals(ca.getStatus()))
            throw new BusinessException("Hanya Kas Bon berstatus POSTED yang dapat dibatalkan cair.");

        int deletedJv = journalService.deleteByTypeAndRemarks(ca.getTenantId(), ca.getCompanyId(),
            "CASH_ADVANCE", "Pencairan Kas Bon " + ca.getDocNo());
        if (deletedJv == 0)
            throw new BusinessException("Jurnal pencairan tidak ditemukan. Kas Bon tidak diubah.");
        cashRepo.deleteAll(cashRepo.findByTenantIdAndCompanyIdAndRemarks(
            ca.getTenantId(), ca.getCompanyId(), "Pencairan Kas Bon: " + ca.getDocNo()));

        ca.setStatus("DRAFT");
        repo.save(ca);
    }

    /** Batal LPJ: hapus jurnal LPJ & kas masuk sisa, kembali ke POSTED. */
    @Transactional
    public void unpostSettle(Long id) {
        CashAdvance ca = repo.findByIdAndTenantIdAndCompanyId(id, context.tenantId(), context.companyId())
            .orElseThrow(() -> new BusinessException("Kas Bon tidak ditemukan pada company aktif."));
        if (!"SETTLED".equals(ca.getStatus()))
            throw new BusinessException("Hanya Kas Bon berstatus SETTLED yang dapat dibatalkan LPJ-nya.");

        int deletedJv = journalService.deleteByTypeAndRemarks(ca.getTenantId(), ca.getCompanyId(),
            "LPJ", "LPJ Kas Bon " + ca.getDocNo());
        if (deletedJv == 0)
            throw new BusinessException("Jurnal LPJ tidak ditemukan. Kas Bon tidak diubah.");
        cashRepo.deleteAll(cashRepo.findByTenantIdAndCompanyIdAndRemarks(
            ca.getTenantId(), ca.getCompanyId(), "Pengembalian Sisa Kas Bon: " + ca.getDocNo()));

        ca.setSettlementDate(null);
        ca.setExpenseAmount(null);
        ca.setReturnAmount(null);
        ca.setStatus("POSTED");
        repo.save(ca);
    }
    @Transactional
    public void settle(Long id, LocalDate settleDate, BigDecimal expenseAmount, BigDecimal returnAmount, String remarks) {
        CashAdvance ca = repo.findByIdAndTenantIdAndCompanyId(id, context.tenantId(), context.companyId())
            .orElseThrow(() -> new BusinessException("Kas Bon tidak ditemukan pada company aktif."));
        if (!"POSTED".equals(ca.getStatus())) throw new BusinessException("Hanya Kas Bon POSTED yang bisa di-LPJ.");

        ca.setSettlementDate(settleDate);
        ca.setExpenseAmount(expenseAmount);
        ca.setReturnAmount(returnAmount);
        ca.setStatus("SETTLED");
        if (remarks != null) ca.setRemarks(ca.getRemarks() + " | LPJ: " + remarks);
        repo.save(ca);

        // Jika ada sisa uang kembali, catat Kas Masuk
        if (returnAmount.compareTo(BigDecimal.ZERO) > 0) {
            CashBankTrx cash = new CashBankTrx();
            cash.setTenantId(context.tenantId()); cash.setCompanyId(context.companyId());
            cash.setDocNo(numberRangeService.generate("CASH_ADVANCE_SETTLE", "CB-LPJ",
                settleDate, ca.getTenantId(), ca.getCompanyId()));
            cash.setDocDate(settleDate); cash.setTrxType("IN"); cash.setBankId(ca.getBankId());
            cash.setAmount(returnAmount); cash.setRemarks("Pengembalian Sisa Kas Bon: " + ca.getDocNo());
            cash.setStatus("POSTED");
            cashRepo.save(cash);
        }

        // JURNAL LPJ:
        // 1. Debit Beban Perjalanan sebesar expenseAmount
        // 2. Debit Kas sebesar returnAmount (jika ada)
        // 3. Kredit Piutang Karyawan sebesar amount (nilai kas bon awal)
        
        java.util.List<JournalService.JournalLine> lines = new java.util.ArrayList<>();
        lines.add(new JournalService.JournalLine(
            accDet.resolveAccountCode(ca.getTenantId(), ca.getCompanyId(), "LPJ", "TRAVEL_EXPENSE"),
            expenseAmount, BigDecimal.ZERO, "Beban Perjalanan Dinas"));
        
        if (returnAmount.compareTo(BigDecimal.ZERO) > 0) {
            lines.add(new JournalService.JournalLine(
                accDet.resolveAccountCode(ca.getTenantId(), ca.getCompanyId(), "LPJ", "BANK"),
                returnAmount, BigDecimal.ZERO, "Kas Kembali"));
        }
        
        lines.add(new JournalService.JournalLine(
            accDet.resolveAccountCode(ca.getTenantId(), ca.getCompanyId(), "LPJ", "EMPLOYEE_RECEIVABLE"),
            BigDecimal.ZERO, ca.getAmount(), "Pelunasan Piutang Karyawan"));

        journalService.createJournal(ca.getTenantId(), ca.getCompanyId(), settleDate, "LPJ", "LPJ Kas Bon " + ca.getDocNo(), lines);
    }
}