package id.analisakoe.fin.service;

import id.analisakoe.common.BusinessException;
import id.analisakoe.fin.entity.AccountDetermination;
import id.analisakoe.fin.repository.AccountDeterminationRepository;
import id.analisakoe.fin.repository.ChartOfAccountRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Automatic Account Determination (seting ala SAP OBYC).
 * Menerjemahkan (trx_key, account_role) -> kode COA per tenant/company.
 * Menggantikan kode akun literal yang sebelumnya di-hardcode di
 * FinanceService, FixedAssetService, InvestmentRevaluationService,
 * NoteService, CashAdvanceService, dan (tahap berikutnya) alur GRN /
 * AP Invoice / Payment.
 */
@Service
public class AccountDeterminationService {

    private final AccountDeterminationRepository accDetRepo;
    private final ChartOfAccountRepository coaRepo;

    public AccountDeterminationService(AccountDeterminationRepository accDetRepo,
                                       ChartOfAccountRepository coaRepo) {
        this.accDetRepo = accDetRepo;
        this.coaRepo = coaRepo;
    }

    /**
     * Kembalikan kode COA untuk (trxKey, accountRole) pada tenant/company.
     * Melempar {@link BusinessException} bila mapping belum dikonfigurasi
     * atau COA-nya tidak aktif — fail-safe: tidak pernah posting ke akun
     * default diam-diam.
     */
    @Transactional(readOnly = true)
    public String resolveAccountCode(Long tenantId, Long companyId, String trxKey, String accountRole) {
        if (tenantId == null || companyId == null)
            throw new BusinessException("Account determination: tenant/company belum aktif.");
        if (trxKey == null || trxKey.isBlank() || accountRole == null || accountRole.isBlank())
            throw new BusinessException("Account determination: trxKey dan accountRole wajib diisi (event "
                + trxKey + "/" + accountRole + ").");

        AccountDetermination det = accDetRepo
            .findByTenantIdAndCompanyIdAndTrxKeyAndAccountRoleAndIsActiveTrue(tenantId, companyId, trxKey, accountRole)
            .orElseThrow(() -> new BusinessException(
                "Seting account determination belum ada untuk event " + trxKey
                + " role " + accountRole + " (company " + companyId
                + "). Lengkapi di menu Account Determination sebelum posting."));

        // COA harus aktif, bukan header, dan milik tenant/company yang sama
        // (aturan yang sama dengan validasi baris jurnal di JournalService).
        coaRepo.findByTenantIdAndCompanyIdAndCodeAndStatusAndIsHeaderFalse(
                tenantId, companyId, det.getAccountCode(), "ACTIVE")
            .orElseThrow(() -> new BusinessException(
                "COA " + det.getAccountCode() + " (" + trxKey + "/" + accountRole
                + ") tidak ditemukan/aktif untuk company " + companyId + "."));

        return det.getAccountCode();
    }
}
