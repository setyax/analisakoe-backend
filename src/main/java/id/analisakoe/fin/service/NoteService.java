package id.analisakoe.fin.service;

import id.analisakoe.context.ContextService;
import org.springframework.beans.factory.annotation.Autowired;

import id.analisakoe.common.BusinessException;
import id.analisakoe.fin.entity.Note;
import id.analisakoe.fin.repository.NoteRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@Service
public class NoteService {

    @Autowired
    private ContextService context;
    private final NoteRepository repo;
    private final JournalService journalService;
    private final AccountDeterminationService accDet;
    private final FiscalPeriodGuardService fiscalPeriodGuard;

    public NoteService(NoteRepository repo, JournalService journalService,
                       AccountDeterminationService accDet, FiscalPeriodGuardService fiscalPeriodGuard) {
        this.repo = repo; this.journalService = journalService; this.accDet = accDet;
        this.fiscalPeriodGuard = fiscalPeriodGuard;
    }

    @Transactional
    public void create(LocalDate date, String type, Long partnerId, BigDecimal amount, String remarks) {
        Note note = new Note();
        note.setTenantId(context.tenantId()); note.setCompanyId(context.companyId());
        note.setDocNo(type + "-" + System.currentTimeMillis());
        note.setDocDate(date); note.setNoteType(type);
        note.setPartnerId(partnerId);
        note.setTotalAmount(amount); note.setTaxAmount(BigDecimal.ZERO); // Asumsi tanpa pajak untuk simplifikasi
        note.setRemarks(remarks); note.setStatus("DRAFT");
        repo.save(note);
    }

    @Transactional
    public void post(Long id) {
        Note note = repo.findByIdAndTenantIdAndCompanyId(id, context.tenantId(), context.companyId()).orElseThrow(() -> new BusinessException("Note tidak ditemukan"));
        if (!"DRAFT".equals(note.getStatus())) throw new BusinessException("Sudah diposting.");

        BigDecimal amount = note.getTotalAmount();

        switch (note.getNoteType()) {
            case "AR_DN":
                // Menambah Piutang Customer (Debit AR, Kredit Pendapatan Lain)
                journalService.createJournal(note.getTenantId(), note.getCompanyId(), note.getDocDate(), "AR_DN", "AR Debit Note " + note.getDocNo(), List.of(
                    new JournalService.JournalLine(
                        accDet.resolveAccountCode(note.getTenantId(), note.getCompanyId(), "AR_DN", "AR"),
                        amount, BigDecimal.ZERO, "Piutang Usaha"),
                    new JournalService.JournalLine(
                        accDet.resolveAccountCode(note.getTenantId(), note.getCompanyId(), "AR_DN", "OTHER_INCOME"),
                        BigDecimal.ZERO, amount, "Pendapatan Lain-lain")
                ));
                break;
            case "AR_CN":
                // Mengurangi Piutang Customer (Debit Diskon/Retur, Kredit AR)
                journalService.createJournal(note.getTenantId(), note.getCompanyId(), note.getDocDate(), "AR_CN", "AR Credit Note " + note.getDocNo(), List.of(
                    new JournalService.JournalLine(
                        accDet.resolveAccountCode(note.getTenantId(), note.getCompanyId(), "AR_CN", "SALES_DISCOUNT"),
                        amount, BigDecimal.ZERO, "Diskon Penjualan"),
                    new JournalService.JournalLine(
                        accDet.resolveAccountCode(note.getTenantId(), note.getCompanyId(), "AR_CN", "AR"),
                        BigDecimal.ZERO, amount, "Piutang Usaha")
                ));
                break;
            case "AP_DN":
                // Mengurangi Hutang Supplier (Debit AP, Kredit Beban Lain/Inventory)
                journalService.createJournal(note.getTenantId(), note.getCompanyId(), note.getDocDate(), "AP_DN", "AP Debit Note " + note.getDocNo(), List.of(
                    new JournalService.JournalLine(
                        accDet.resolveAccountCode(note.getTenantId(), note.getCompanyId(), "AP_DN", "AP"),
                        amount, BigDecimal.ZERO, "Hutang Usaha"),
                    new JournalService.JournalLine(
                        accDet.resolveAccountCode(note.getTenantId(), note.getCompanyId(), "AP_DN", "INVENTORY"),
                        BigDecimal.ZERO, amount, "Pengurangan Persediaan/Beban")
                ));
                break;
            case "AP_CN":
                // Menambah Hutang Supplier (Debit Beban Lain, Kredit AP)
                journalService.createJournal(note.getTenantId(), note.getCompanyId(), note.getDocDate(), "AP_CN", "AP Credit Note " + note.getDocNo(), List.of(
                    new JournalService.JournalLine(
                        accDet.resolveAccountCode(note.getTenantId(), note.getCompanyId(), "AP_CN", "MISC_EXPENSE"),
                        amount, BigDecimal.ZERO, "Beban Lain-lain"),
                    new JournalService.JournalLine(
                        accDet.resolveAccountCode(note.getTenantId(), note.getCompanyId(), "AP_CN", "AP"),
                        BigDecimal.ZERO, amount, "Hutang Usaha")
                ));
                break;
        }

        note.setStatus("POSTED");
        repo.save(note);
    }

    /** Update note — hanya yang masih DRAFT. */
    @Transactional
    public void update(Long id, LocalDate date, String type, Long partnerId, BigDecimal amount, String remarks) {
        Note note = repo.findByIdAndTenantIdAndCompanyId(id, context.tenantId(), context.companyId()).orElseThrow(() -> new BusinessException("Note tidak ditemukan"));
        if (!"DRAFT".equals(note.getStatus()))
            throw new BusinessException("Hanya Note berstatus DRAFT yang dapat diedit. Unpost dulu jika sudah diposting.");
        note.setDocDate(date);
        note.setNoteType(type);
        note.setPartnerId(partnerId);
        note.setTotalAmount(amount);
        note.setRemarks(remarks);
        repo.save(note);
    }

    /**
     * Unpost: kembalikan ke DRAFT dengan membentuk JURNAL REVERSE
     * (immutability SAP FI — dokumen GL tidak pernah dihapus).
     * Periode akuntansi divalidasi FiscalPeriodGuardService SEBELUM
     * jurnal pembalik dibentuk; jurnal pembalik merujuk dokumen asal
     * (refType NOTE, refId note id).
     */
    @Transactional
    public void unpost(Long id) {
        Note note = repo.findByIdAndTenantIdAndCompanyId(id, context.tenantId(), context.companyId()).orElseThrow(() -> new BusinessException("Note tidak ditemukan"));
        if (!"POSTED".equals(note.getStatus()))
            throw new BusinessException("Hanya Note berstatus POSTED yang dapat di-unpost.");

        // === FISCAL PERIOD GUARD — sebelum pembentukan jurnal pembalik ===
        fiscalPeriodGuard.assertOpen(note.getTenantId(), note.getCompanyId(),
            note.getDocDate(), "NOTE_REVERSAL", note.getDocNo());

        // Mapping reversal dari account determination (pola unpostAr/unpostAp)
        String revKey = note.getNoteType() + "_REVERSAL";
        BigDecimal amount = note.getTotalAmount();

        var lines = new java.util.ArrayList<JournalService.JournalLine>();
        switch (note.getNoteType()) {
            case "AR_DN":
                // Posting: Dr AR / Cr OTHER_INCOME -> reversal: Dr OTHER_INCOME / Cr AR
                lines.add(new JournalService.JournalLine(
                    accDet.resolveAccountCode(note.getTenantId(), note.getCompanyId(), revKey, "OTHER_INCOME"),
                    amount, BigDecimal.ZERO, "Pendapatan Lain-lain (Reversal)"));
                lines.add(new JournalService.JournalLine(
                    accDet.resolveAccountCode(note.getTenantId(), note.getCompanyId(), revKey, "AR"),
                    BigDecimal.ZERO, amount, "Piutang Usaha (Reversal)"));
                break;
            case "AR_CN":
                // Posting: Dr SALES_DISCOUNT / Cr AR -> reversal: Dr AR / Cr SALES_DISCOUNT
                lines.add(new JournalService.JournalLine(
                    accDet.resolveAccountCode(note.getTenantId(), note.getCompanyId(), revKey, "AR"),
                    amount, BigDecimal.ZERO, "Piutang Usaha (Reversal)"));
                lines.add(new JournalService.JournalLine(
                    accDet.resolveAccountCode(note.getTenantId(), note.getCompanyId(), revKey, "SALES_DISCOUNT"),
                    BigDecimal.ZERO, amount, "Diskon Penjualan (Reversal)"));
                break;
            case "AP_DN":
                // Posting: Dr AP / Cr INVENTORY -> reversal: Dr INVENTORY / Cr AP
                lines.add(new JournalService.JournalLine(
                    accDet.resolveAccountCode(note.getTenantId(), note.getCompanyId(), revKey, "INVENTORY"),
                    amount, BigDecimal.ZERO, "Pengurangan Persediaan/Beban (Reversal)"));
                lines.add(new JournalService.JournalLine(
                    accDet.resolveAccountCode(note.getTenantId(), note.getCompanyId(), revKey, "AP"),
                    BigDecimal.ZERO, amount, "Hutang Usaha (Reversal)"));
                break;
            case "AP_CN":
                // Posting: Dr MISC_EXPENSE / Cr AP -> reversal: Dr AP / Cr MISC_EXPENSE
                lines.add(new JournalService.JournalLine(
                    accDet.resolveAccountCode(note.getTenantId(), note.getCompanyId(), revKey, "AP"),
                    amount, BigDecimal.ZERO, "Hutang Usaha (Reversal)"));
                lines.add(new JournalService.JournalLine(
                    accDet.resolveAccountCode(note.getTenantId(), note.getCompanyId(), revKey, "MISC_EXPENSE"),
                    BigDecimal.ZERO, amount, "Beban Lain-lain (Reversal)"));
                break;
            default:
                throw new BusinessException("Tipe note tidak dikenal: " + note.getNoteType());
        }

        // Jurnal pembalik merujuk dokumen asal (audit trail tetap utuh)
        journalService.createJournal(note.getTenantId(), note.getCompanyId(), note.getDocDate(), "REVERSE",
            "Unpost " + note.getNoteType() + " " + note.getDocNo(),
            "NOTE", note.getId(), lines);

        note.setStatus("DRAFT");
        repo.save(note);
    }

    /** Hapus note — hanya yang masih DRAFT. */
    @Transactional
    public void delete(Long id) {
        Note note = repo.findByIdAndTenantIdAndCompanyId(id, context.tenantId(), context.companyId()).orElseThrow(() -> new BusinessException("Note tidak ditemukan"));
        if (!"DRAFT".equals(note.getStatus()))
            throw new BusinessException("Hanya Note berstatus DRAFT yang dapat dihapus. Unpost dulu jika sudah diposting.");
        repo.delete(note);
    }
}