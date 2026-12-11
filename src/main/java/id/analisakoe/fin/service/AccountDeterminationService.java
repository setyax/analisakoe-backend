package id.analisakoe.fin.service;

import id.analisakoe.common.BusinessException;
import id.analisakoe.fin.entity.AccountDetermination;
import id.analisakoe.fin.repository.AccountDeterminationRepository;
import id.analisakoe.fin.repository.ChartOfAccountRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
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

    @PersistenceContext
    private EntityManager em;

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

    /**
     * Katalog default semua mapping (identik dengan seed V72–V74):
     * (module, trx_key, account_role, account_code).
     */
    private static final String[][] DEFAULT_CATALOG = {
        // ===== FI =====
        {"FI","AR_COLLECT","BANK","1102"},           {"FI","AR_COLLECT","AR","1201"},
        {"FI","AR_COLLECT_REVERSAL","AR","1201"},   {"FI","AR_COLLECT_REVERSAL","BANK","1102"},
        {"FI","AP_PAY","AP","2101"},               {"FI","AP_PAY","BANK","1102"},
        {"FI","AP_PAYMENT_REVERSAL","BANK","1102"},{"FI","AP_PAYMENT_REVERSAL","AP","2101"},
        {"FI","ASSET_CAP","ASSET_COST","1404"},    {"FI","ASSET_CAP","AP","2101"},
        {"FI","DEPR","DEPR_EXPENSE","6199"},       {"FI","DEPR","ACCUM_DEPR","1491"},
        {"FI","FVTPL_GAIN","INVESTMENT","1104"},   {"FI","FVTPL_GAIN","FV_GAIN","8101"},
        {"FI","FVTPL_LOSS","FV_LOSS","8102"},      {"FI","FVTPL_LOSS","INVESTMENT","1104"},
        {"FI","AR_DN","AR","1201"},               {"FI","AR_DN","OTHER_INCOME","4103"},
        {"FI","AR_CN","SALES_DISCOUNT","4102"},    {"FI","AR_CN","AR","1201"},
        {"FI","AP_DN","AP","2101"},               {"FI","AP_DN","INVENTORY","1301"},
        {"FI","AP_CN","MISC_EXPENSE","6198"},      {"FI","AP_CN","AP","2101"},
        {"FI","CASH_ADVANCE","EMPLOYEE_RECEIVABLE","1103"}, {"FI","CASH_ADVANCE","BANK","1102"},
        {"FI","LPJ","TRAVEL_EXPENSE","6104"},      {"FI","LPJ","BANK","1102"},
        {"FI","LPJ","EMPLOYEE_RECEIVABLE","1103"},
        {"FI","AR_DN_REVERSAL","OTHER_INCOME","4103"}, {"FI","AR_DN_REVERSAL","AR","1201"},
        {"FI","AR_CN_REVERSAL","AR","1201"},          {"FI","AR_CN_REVERSAL","SALES_DISCOUNT","4102"},
        {"FI","AP_DN_REVERSAL","INVENTORY","1301"},   {"FI","AP_DN_REVERSAL","AP","2101"},
        {"FI","AP_CN_REVERSAL","AP","2101"},          {"FI","AP_CN_REVERSAL","MISC_EXPENSE","6198"},
        // ===== MM =====
        {"MM","GRN","INVENTORY","1301"},           {"MM","GRN","GR_IR_CLEARING","2102"},
        {"MM","AP_INVOICE","GR_IR_CLEARING","2102"}, {"MM","AP_INVOICE","PPN_MASUKAN","1105"},
        {"MM","AP_INVOICE","AP","2101"},
        {"MM","GRN_REVERSAL","GR_IR_CLEARING","2102"}, {"MM","GRN_REVERSAL","INVENTORY","1301"},
        {"MM","GRN_VOID","GR_IR_CLEARING","2102"},    {"MM","GRN_VOID","INVENTORY","1301"},
        {"MM","AP_INVOICE_REVERSAL","AP","2101"},      {"MM","AP_INVOICE_REVERSAL","GR_IR_CLEARING","2102"},
        {"MM","AP_INVOICE_REVERSAL","PPN_MASUKAN","1105"},
        {"MM","AP_INVOICE_VOID","AP","2101"},         {"MM","AP_INVOICE_VOID","GR_IR_CLEARING","2102"},
        {"MM","AP_INVOICE_VOID","PPN_MASUKAN","1105"},
        {"MM","PURCHASE_RETURN","AP","2101"},          {"MM","PURCHASE_RETURN","PURCHASE_RETURN","5102"},
        {"MM","PURCHASE_RETURN","INVENTORY","1301"},   {"MM","PURCHASE_RETURN","PPN_MASUKAN","1105"},
        {"MM","PURCHASE_RETURN_REVERSAL","AP","2101"}, {"MM","PURCHASE_RETURN_REVERSAL","PURCHASE_RETURN","5102"},
        {"MM","PURCHASE_RETURN_REVERSAL","INVENTORY","1301"}, {"MM","PURCHASE_RETURN_REVERSAL","PPN_MASUKAN","1105"},
        {"MM","INV_ADJ_DB","INVENTORY","1301"},       {"MM","INV_ADJ_DB","INV_GAIN","8103"},
        {"MM","INV_ADJ_CR","INV_LOSS","6197"},       {"MM","INV_ADJ_CR","INVENTORY","1301"},
        // ===== SD =====
        {"SD","COGS","COGS","5101"},               {"SD","COGS","INVENTORY","1301"},
        {"SD","COGS_REVERSAL","INVENTORY","1301"},  {"SD","COGS_REVERSAL","COGS","5101"},
        {"SD","SALES","AR","1201"},               {"SD","SALES","SALES_REV","4101"},
        {"SD","SALES","PPN_KELUARAN","2201"},
        {"SD","SALES_REVERSAL","SALES_REV","4101"},  {"SD","SALES_REVERSAL","PPN_KELUARAN","2201"},
        {"SD","SALES_REVERSAL","AR","1201"},
        {"SD","SALES_RETURN","SALES_RETURN","4102"},  {"SD","SALES_RETURN","PPN_KELUARAN","2201"},
        {"SD","SALES_RETURN","AR","1201"},
        {"SD","SALES_RETURN_REVERSE","AR","1201"},    {"SD","SALES_RETURN_REVERSE","SALES_RETURN","4102"},
        {"SD","SALES_RETURN_REVERSE","PPN_KELUARAN","2201"}
    };

    /**
     * Generate Default Mapping untuk perusahaan (tenant/company) aktif:
     * menanam seluruh katalog default yang COA-nya tersedia & aktif.
     * Baris yang sudah ada tidak ditimpa. Mengembalikan jumlah baris baru.
     */
    @Transactional
    public int generateDefaults(Long tenantId, Long companyId, Long userId) {
        if (tenantId == null || companyId == null)
            throw new BusinessException("Generate default: tenant/company belum aktif.");

        StringBuilder values = new StringBuilder();
        for (String[] m : DEFAULT_CATALOG) {
            if (values.length() > 0) values.append(", ");
            values.append("('")
                .append(m[0]).append("','")
                .append(m[1]).append("','")
                .append(m[2]).append("','")
                .append(m[3]).append("')");
        }

        String sql =
            "INSERT INTO fin.account_determination " +
            "(tenant_id, company_id, module, trx_key, account_role, account_code, created_by) " +
            "SELECT :tenantId, :companyId, m.module, m.trx_key, m.account_role, m.account_code, :userId " +
            "FROM (VALUES " + values + ") AS m(module, trx_key, account_role, account_code) " +
            "JOIN fin.chart_of_account c ON c.tenant_id = :tenantId AND c.company_id = :companyId " +
            " AND c.code = m.account_code AND c.status = 'ACTIVE' AND c.is_header = false " +
            "ON CONFLICT (tenant_id, company_id, trx_key, account_role) DO NOTHING";

        return em.createNativeQuery(sql)
            .setParameter("tenantId", tenantId)
            .setParameter("companyId", companyId)
            .setParameter("userId", userId)
            .executeUpdate();
    }
}
