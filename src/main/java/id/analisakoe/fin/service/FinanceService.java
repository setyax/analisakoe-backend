package id.analisakoe.fin.service;

import id.analisakoe.context.ContextService;
import id.analisakoe.core.service.NumberRangeService;
import org.springframework.beans.factory.annotation.Autowired;

import id.analisakoe.common.BusinessException;
import id.analisakoe.fin.entity.ApPayment;
import id.analisakoe.fin.entity.ArCollection;
import id.analisakoe.fin.repository.ApPaymentRepository;
import id.analisakoe.fin.repository.ArCollectionRepository;
import id.analisakoe.fin.repository.CashBankTrxRepository;
import id.analisakoe.fin.entity.CashBankTrx;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@Service
public class FinanceService {

    private static final Logger log = LoggerFactory.getLogger(FinanceService.class);

    @Autowired
    private ContextService context;
    private final ArCollectionRepository arRepo;
    private final ApPaymentRepository apRepo;
    private final CashBankTrxRepository cashRepo;
    private final JournalService journalService;
    private final NumberRangeService numberRangeService;
    private final AccountDeterminationService accDet;

    public FinanceService(ArCollectionRepository arRepo, ApPaymentRepository apRepo,
                          CashBankTrxRepository cashRepo, JournalService journalService,
                          NumberRangeService numberRangeService,
                          AccountDeterminationService accDet) {
        this.arRepo = arRepo;
        this.apRepo = apRepo;
        this.cashRepo = cashRepo;
        this.journalService = journalService;
        this.numberRangeService = numberRangeService;
        this.accDet = accDet;
    }

    private ArCollection ownedAr(Long id) {
        return arRepo.findByIdAndTenantIdAndCompanyId(id, context.tenantId(), context.companyId())
            .orElseThrow(() -> new BusinessException("AR tidak ditemukan pada company aktif."));
    }

    private ApPayment ownedAp(Long id) {
        return apRepo.findByIdAndTenantIdAndCompanyId(id, context.tenantId(), context.companyId())
            .orElseThrow(() -> new BusinessException("AP tidak ditemukan pada company aktif."));
    }

    private void validateAmount(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0)
            throw new BusinessException("Nominal harus lebih dari nol.");
    }

    @Transactional
    public void saveArCollection(LocalDate date, Long customerId, Long bankId, BigDecimal amount, String remarks) {
        validateAmount(amount);
        ArCollection ar = new ArCollection();
        ar.setTenantId(context.tenantId());
        ar.setCompanyId(context.companyId());
        ar.setDocNo(numberRangeService.generate("AR_COLLECT", "AR", date, context.tenantId(), context.companyId()));
        ar.setDocDate(date);
        ar.setCustomerId(customerId);
        ar.setBankId(bankId);
        ar.setAmount(amount);
        ar.setRemarks(remarks);
        ar.setStatus("DRAFT");
        arRepo.save(ar);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void postArCollection(Long id) {
        ArCollection ar = ownedAr(id);
        if (!"DRAFT".equals(ar.getStatus())) throw new BusinessException("Sudah diposting.");

        CashBankTrx cash = new CashBankTrx();
        cash.setTenantId(ar.getTenantId());
        cash.setCompanyId(ar.getCompanyId());
        cash.setDocNo(numberRangeService.generate("CB_AR", "CBAR", ar.getDocDate(), ar.getTenantId(), ar.getCompanyId()));
        cash.setDocDate(ar.getDocDate());
        cash.setTrxType("IN");
        cash.setBankId(ar.getBankId());
        cash.setAmount(ar.getAmount());
        cash.setRemarks("Pelunasan Piutang: " + ar.getDocNo());
        cash.setStatus("POSTED");
        cashRepo.save(cash);

        journalService.createJournal(ar.getTenantId(), ar.getCompanyId(), ar.getDocDate(), "AR_COLLECT",
            "Pelunasan Piutang " + ar.getDocNo(), List.of(
                new JournalService.JournalLine(
                    accDet.resolveAccountCode(ar.getTenantId(), ar.getCompanyId(), "AR_COLLECT", "BANK"),
                    ar.getAmount(), BigDecimal.ZERO, "Kas/Bank"),
                new JournalService.JournalLine(
                    accDet.resolveAccountCode(ar.getTenantId(), ar.getCompanyId(), "AR_COLLECT", "AR"),
                    BigDecimal.ZERO, ar.getAmount(), "Piutang Usaha")
            ));
        ar.setStatus("POSTED");
        arRepo.save(ar);
    }

    @Transactional
    public void saveApPayment(LocalDate date, Long supplierId, Long bankId, BigDecimal amount, String remarks) {
        validateAmount(amount);
        ApPayment ap = new ApPayment();
        ap.setTenantId(context.tenantId());
        ap.setCompanyId(context.companyId());
        ap.setDocNo(numberRangeService.generate("AP_PAY", "AP", date, context.tenantId(), context.companyId()));
        ap.setDocDate(date);
        ap.setSupplierId(supplierId);
        ap.setBankId(bankId);
        ap.setAmount(amount);
        ap.setRemarks(remarks);
        ap.setStatus("DRAFT");
        apRepo.save(ap);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void postApPayment(Long id) {
        ApPayment ap = ownedAp(id);
        if (!"DRAFT".equals(ap.getStatus())) throw new BusinessException("Sudah diposting.");

        CashBankTrx cash = new CashBankTrx();
        cash.setTenantId(ap.getTenantId());
        cash.setCompanyId(ap.getCompanyId());
        cash.setDocNo(numberRangeService.generate("CB_AP", "CBAP", ap.getDocDate(), ap.getTenantId(), ap.getCompanyId()));
        cash.setDocDate(ap.getDocDate());
        cash.setTrxType("OUT");
        cash.setBankId(ap.getBankId());
        cash.setAmount(ap.getAmount());
        cash.setRemarks("Pelunasan Hutang: " + ap.getDocNo());
        cash.setStatus("POSTED");
        cashRepo.save(cash);

        journalService.createJournal(ap.getTenantId(), ap.getCompanyId(), ap.getDocDate(), "AP_PAY",
            "Pelunasan Hutang " + ap.getDocNo(), List.of(
                new JournalService.JournalLine(
                    accDet.resolveAccountCode(ap.getTenantId(), ap.getCompanyId(), "AP_PAY", "AP"),
                    ap.getAmount(), BigDecimal.ZERO, "Hutang Usaha"),
                new JournalService.JournalLine(
                    accDet.resolveAccountCode(ap.getTenantId(), ap.getCompanyId(), "AP_PAY", "BANK"),
                    BigDecimal.ZERO, ap.getAmount(), "Kas/Bank")
            ));
        ap.setStatus("POSTED");
        apRepo.save(ap);
    }

    // ==================== UNPOST & BATCH ====================

    @Transactional
    public void unpostArCollection(Long id) {
        ArCollection ar = ownedAr(id);
        if (!"POSTED".equals(ar.getStatus())) throw new BusinessException("Hanya status POSTED yang bisa di-Unpost.");

        journalService.createJournal(ar.getTenantId(), ar.getCompanyId(), ar.getDocDate(), "REVERSE",
            "Unpost Pelunasan Piutang " + ar.getDocNo(), List.of(
                new JournalService.JournalLine(
                    accDet.resolveAccountCode(ar.getTenantId(), ar.getCompanyId(), "AR_COLLECT_REVERSAL", "AR"),
                    ar.getAmount(), BigDecimal.ZERO, "Piutang Usaha (Reversal)"),
                new JournalService.JournalLine(
                    accDet.resolveAccountCode(ar.getTenantId(), ar.getCompanyId(), "AR_COLLECT_REVERSAL", "BANK"),
                    BigDecimal.ZERO, ar.getAmount(), "Kas/Bank (Reversal)")
            ));

        voidCashForDoc(ar.getTenantId(), ar.getCompanyId(), ar.getDocNo());

        ar.setStatus("DRAFT");
        arRepo.save(ar);
    }

    @Transactional
    public void unpostApPayment(Long id) {
        ApPayment ap = ownedAp(id);
        if (!"POSTED".equals(ap.getStatus())) throw new BusinessException("Hanya status POSTED yang bisa di-Unpost.");

        journalService.createJournal(ap.getTenantId(), ap.getCompanyId(), ap.getDocDate(), "REVERSE",
            "Unpost Pelunasan Hutang " + ap.getDocNo(), List.of(
                new JournalService.JournalLine(
                    accDet.resolveAccountCode(ap.getTenantId(), ap.getCompanyId(), "AP_PAYMENT_REVERSAL", "BANK"),
                    ap.getAmount(), BigDecimal.ZERO, "Kas/Bank (Reversal)"),
                new JournalService.JournalLine(
                    accDet.resolveAccountCode(ap.getTenantId(), ap.getCompanyId(), "AP_PAYMENT_REVERSAL", "AP"),
                    BigDecimal.ZERO, ap.getAmount(), "Hutang Usaha (Reversal)")
            ));

        voidCashForDoc(ap.getTenantId(), ap.getCompanyId(), ap.getDocNo());

        ap.setStatus("DRAFT");
        apRepo.save(ap);
    }

    private void voidCashForDoc(Long tenantId, Long companyId, String docNo) {
        List<CashBankTrx> cbs = cashRepo
            .findByTenantIdAndCompanyIdAndRemarksContainingOrderByDocDateDesc(tenantId, companyId, docNo);
        for (CashBankTrx cb : cbs) {
            cb.setStatus("VOID");
            cashRepo.save(cb);
        }
    }

    public int batchPostAr(List<Long> ids) {
        return batchPost(ids, this::postArCollection, "AR");
    }

    public int batchPostAp(List<Long> ids) {
        return batchPost(ids, this::postApPayment, "AP");
    }

    private int batchPost(List<Long> ids, java.util.function.LongConsumer poster, String label) {
        int count = 0;
        StringBuilder errors = new StringBuilder();
        for (Long id : ids) {
            try {
                poster.accept(id);
                count++;
            } catch (RuntimeException e) {
                log.warn("Gagal post {} id={}: {}", label, id, e.getMessage());
                errors.append("- id ").append(id).append(": ").append(e.getMessage()).append("; ");
            }
        }
        if (errors.length() > 0)
            throw new BusinessException("Gagal posting sebagian " + label + ": " + errors);
        return count;
    }
}
