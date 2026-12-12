package id.analisakoe.admin.service;

import id.analisakoe.common.BusinessException;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Wizard Copy Setup Antar Company (seting SAP "Copy Company").
 * Menyalin Chart of Accounts (+remap parent), Account Determination,
 * Customer (+remap ar_account_id) dan Supplier (+remap ap_account_id)
 * dari Company Sumber ke Company Tujuan dalam tenant yang sama.
 *
 * RLS: RlsDataSource mengunci koneksi ke app.company_id dari ContextHolder.
 * Di dalam satu @Transactional (satu koneksi fisik), konteks company
 * dipindah manual via set_config('app.company_id', ..., false) — wrapper
 * tidak menimpanya karena nilai cache-nya masih = ContextHolder, dan
 * konteks dikembalikan ke company aktif di blok finally.
 */
@Service
public class CompanyCopyWizardService {

    @PersistenceContext
    private EntityManager em;

    public record CopyOptions(boolean coa, boolean accountDetermination,
                              boolean customers, boolean suppliers) {}

    public record CopyResult(int coaCopied, int coaParentRemapped,
                             int accDetCopied, int accDetSkippedNoCoa,
                             int customersCopied, int suppliersCopied,
                             int customersSkipped, int suppliersSkipped) {}

    @Transactional
    public CopyResult copy(Long tenantId, Long userId,
                           Long sourceCompanyId, Long targetCompanyId,
                           CopyOptions opt) {
        if (sourceCompanyId == null || targetCompanyId == null)
            throw new BusinessException("Company sumber dan tujuan wajib dipilih.");
        if (sourceCompanyId.equals(targetCompanyId))
            throw new BusinessException("Company sumber dan tujuan tidak boleh sama.");
        if (!opt.coa() && !opt.accountDetermination() && !opt.customers() && !opt.suppliers())
            throw new BusinessException("Pilih minimal satu jenis data yang akan disalin.");

        Long originalCompanyId = currentCompanyId();

        // Validasi: kedua company harus milik tenant ini (baca dengan
        // konteks company di-RESET agar RLS hanya menyaring tenant).
        em.createNativeQuery("RESET app.company_id").executeUpdate();
        List<Object[]> comps = em.createNativeQuery(
                "SELECT id, tenant_id FROM core.company WHERE id IN (:s, :t)")
            .setParameter("s", sourceCompanyId).setParameter("t", targetCompanyId)
            .getResultList();
        if (comps.size() != 2)
            throw new BusinessException("Company sumber/tujuan tidak ditemukan pada tenant ini.");
        for (Object[] c : comps) {
            if (tenantId == null || ((Number) c[1]).longValue() != tenantId.longValue())
                throw new BusinessException("Company hanya boleh disalin di dalam tenant yang sama.");
        }

        try {
            // ===== 1) COA =====
            // Peta lama: id COA sumber -> code, dan code -> id COA baru di target
            Map<Object, String> oldIdToCode = new HashMap<>();
            Map<String, Long> codeToNewId = new HashMap<>();
            List<Object[]> sourceCoa = List.of();
            int coaCopied = 0, coaRemapped = 0;

            // Peta id->code COA sumber selalu dibutuhkan untuk remap AR/AP account
            switchCompany(tenantId, sourceCompanyId);
            for (Object[] r : (List<Object[]>) em.createNativeQuery(
                    "SELECT id, code FROM fin.chart_of_account WHERE tenant_id = :tenantId AND company_id = :compId")
                .setParameter("tenantId", tenantId).setParameter("compId", sourceCompanyId)
                .getResultList()) {
                oldIdToCode.put(r[0], String.valueOf(r[1]));
            }

            if (opt.coa()) {
                sourceCoa = em.createNativeQuery("""
                    SELECT id, code, name, account_type, parent_id, is_header, currency,
                           status, normal_balance, is_reconciliation, is_bank_account,
                           tax_code, description, is_active, level
                    FROM fin.chart_of_account
                    WHERE tenant_id = :tenantId AND company_id = :compId
                    ORDER BY code
                    """).setParameter("tenantId", tenantId)
                      .setParameter("compId", sourceCompanyId)
                      .getResultList();

                switchCompany(tenantId, targetCompanyId);
                Set<String> existingCodes = new HashSet<>();
                for (Object c : em.createNativeQuery(
                        "SELECT code FROM fin.chart_of_account WHERE tenant_id = :tenantId AND company_id = :compId")
                    .setParameter("tenantId", tenantId).setParameter("compId", targetCompanyId)
                    .getResultList()) {
                    existingCodes.add(String.valueOf(c));
                }

                Map<Object, Long> oldIdToNewId = new HashMap<>();
                for (Object[] r : sourceCoa) {
                    String code = String.valueOf(r[1]);
                    Long mappedId;
                    if (existingCodes.contains(code)) {
                        // Skip if code exists — petakan ke id COA target yang sudah ada
                        Object existingId = em.createNativeQuery(
                                "SELECT id FROM fin.chart_of_account WHERE tenant_id = :tenantId AND company_id = :compId AND code = :code")
                            .setParameter("tenantId", tenantId).setParameter("compId", targetCompanyId)
                            .setParameter("code", code).getSingleResult();
                        mappedId = ((Number) existingId).longValue();
                    } else {
                        Object newId = em.createNativeQuery("""
                            INSERT INTO fin.chart_of_account
                            (tenant_id, company_id, code, name, account_type, parent_id, is_header,
                             currency, status, normal_balance, is_reconciliation, is_bank_account,
                             tax_code, description, is_active, level)
                            VALUES (:tenantId, :compId, :code, :name, :accType, NULL, :isHeader,
                             :currency, :status, :normalBalance, :isRecon, :isBank,
                             :taxCode, :description, :isActive, :level)
                            RETURNING id
                            """)
                            .setParameter("tenantId", tenantId).setParameter("compId", targetCompanyId)
                            .setParameter("code", code).setParameter("name", r[2])
                            .setParameter("accType", r[3]).setParameter("isHeader", r[5])
                            .setParameter("currency", r[6]).setParameter("status", r[7])
                            .setParameter("normalBalance", r[8]).setParameter("isRecon", r[9])
                            .setParameter("isBank", r[10]).setParameter("taxCode", r[11])
                            .setParameter("description", r[12]).setParameter("isActive", r[13])
                            .setParameter("level", r[14])
                            .getSingleResult();
                        mappedId = ((Number) newId).longValue();
                        coaCopied++;
                    }
                    oldIdToNewId.put(r[0], mappedId);
                    codeToNewId.put(code, mappedId);
                }

                // Remap parent_id ke ID COA baru milik company tujuan
                for (Object[] r : sourceCoa) {
                    if (r[4] == null) continue;
                    Long newId = oldIdToNewId.get(r[0]);
                    Long newParentId = oldIdToNewId.get(r[4]);
                    if (newId == null || newParentId == null || newId.equals(newParentId)) continue;
                    em.createNativeQuery(
                            "UPDATE fin.chart_of_account SET parent_id = :pid " +
                            "WHERE id = :id AND tenant_id = :tenantId AND company_id = :compId")
                        .setParameter("pid", newParentId).setParameter("id", newId)
                        .setParameter("tenantId", tenantId).setParameter("compId", targetCompanyId)
                        .executeUpdate();
                    coaRemapped++;
                }
            } else {
                // Tanpa salin COA: cukup peta code -> id COA target (untuk remap)
                switchCompany(tenantId, targetCompanyId);
                for (Object[] r : (List<Object[]>) em.createNativeQuery(
                        "SELECT code, id FROM fin.chart_of_account WHERE tenant_id = :tenantId AND company_id = :compId")
                    .setParameter("tenantId", tenantId).setParameter("compId", targetCompanyId)
                    .getResultList()) {
                    codeToNewId.put(String.valueOf(r[0]), ((Number) r[1]).longValue());
                }
            }

            // ===== 2) ACCOUNT DETERMINATION =====
            int accDetCopied = 0, accDetSkipped = 0;
            if (opt.accountDetermination()) {
                switchCompany(tenantId, sourceCompanyId);
                List<Object[]> srcAccDet = em.createNativeQuery(
                        "SELECT module, trx_key, account_role, account_code, valuation_class " +
                        "FROM fin.account_determination WHERE tenant_id = :tenantId AND company_id = :compId " +
                        "AND is_active = true ORDER BY module, trx_key, account_role, valuation_class")
                    .setParameter("tenantId", tenantId).setParameter("compId", sourceCompanyId)
                    .getResultList();

                switchCompany(tenantId, targetCompanyId);
                Set<String> existingKeys = new HashSet<>();
                for (Object[] r : (List<Object[]>) em.createNativeQuery(
                        "SELECT trx_key, account_role FROM fin.account_determination WHERE tenant_id = :tenantId AND company_id = :compId")
                    .setParameter("tenantId", tenantId).setParameter("compId", targetCompanyId)
                    .getResultList()) {
                    existingKeys.add(r[0] + "|" + r[1]);
                }

                for (Object[] r : srcAccDet) {
                    String key = r[1] + "|" + r[2];
                    if (existingKeys.contains(key)) continue;   // skip mapping yang sudah ada
                    String accountCode = String.valueOf(r[3]);
                    if (!codeToNewId.containsKey(accountCode)) { accDetSkipped++; continue; }
                    em.createNativeQuery(
                            "INSERT INTO fin.account_determination " +
                            "(tenant_id, company_id, module, trx_key, account_role, valuation_class, account_code, is_active, created_by) " +
                            "VALUES (:tenantId, :compId, :module, :trxKey, :role, :vc, :code, true, :userId) " +
                            "ON CONFLICT (tenant_id, company_id, trx_key, account_role, valuation_class) DO NOTHING")
                        .setParameter("tenantId", tenantId).setParameter("compId", targetCompanyId)
                        .setParameter("module", r[0]).setParameter("trxKey", r[1])
                        .setParameter("role", r[2]).setParameter("code", accountCode)
                        .setParameter("vc", r[4] == null ? "DEFAULT" : String.valueOf(r[4]))
                        .setParameter("userId", userId)
                        .executeUpdate();
                    accDetCopied++;
                }
            }

            // ===== 3) CUSTOMER =====
            int customersCopied = 0, customersSkipped = 0;
            if (opt.customers()) {
                switchCompany(tenantId, sourceCompanyId);
                List<Object[]> srcCust = em.createNativeQuery("""
                    SELECT code, name, tax_id, currency, credit_limit, payment_term_days,
                           status, npwp, nitku, is_pkp, default_tax_id, payment_term_id,
                           customer_group, contact_person, phone, email,
                           billing_address, shipping_address, city, postal_code, ar_account_id
                    FROM md.customer
                    WHERE tenant_id = :tenantId AND company_id = :compId AND deleted_at IS NULL
                    ORDER BY code
                    """).setParameter("tenantId", tenantId).setParameter("compId", sourceCompanyId)
                      .getResultList();

                switchCompany(tenantId, targetCompanyId);
                Set<String> existingCodes = new HashSet<>();
                for (Object c : em.createNativeQuery(
                        "SELECT code FROM md.customer WHERE tenant_id = :tenantId AND company_id = :compId AND deleted_at IS NULL")
                    .setParameter("tenantId", tenantId).setParameter("compId", targetCompanyId)
                    .getResultList()) {
                    existingCodes.add(String.valueOf(c));
                }

                for (Object[] r : srcCust) {
                    String code = String.valueOf(r[0]);
                    if (existingCodes.contains(code)) { customersSkipped++; continue; } // Skip if exists
                    em.createNativeQuery("""
                        INSERT INTO md.customer
                        (tenant_id, company_id, code, name, tax_id, currency, credit_limit,
                         payment_term_days, status, npwp, nitku, is_pkp, default_tax_id,
                         payment_term_id, customer_group, contact_person, phone, email,
                         billing_address, shipping_address, city, postal_code, ar_account_id)
                        VALUES (:tenantId, :compId, :code, :name, :taxId, :currency, :creditLimit,
                         :payTerm, :status, :npwp, :nitku, :isPkp, :defaultTaxId,
                         :paymentTermId, :custGroup, :contact, :phone, :email,
                         :billAddr, :shipAddr, :city, :postalCode, :arAccountId)
                        """)
                        .setParameter("tenantId", tenantId).setParameter("compId", targetCompanyId)
                        .setParameter("code", code).setParameter("name", r[1])
                        .setParameter("taxId", r[2]).setParameter("currency", r[3])
                        .setParameter("creditLimit", toBig(r[4])).setParameter("payTerm", r[5])
                        .setParameter("status", r[6]).setParameter("npwp", r[7])
                        .setParameter("nitku", r[8]).setParameter("isPkp", r[9])
                        .setParameter("defaultTaxId", r[10]).setParameter("paymentTermId", r[11])
                        .setParameter("custGroup", r[12]).setParameter("contact", r[13])
                        .setParameter("phone", r[14]).setParameter("email", r[15])
                        .setParameter("billAddr", r[16]).setParameter("shipAddr", r[17])
                        .setParameter("city", r[18]).setParameter("postalCode", r[19])
                        .setParameter("arAccountId", remapCoa(r[20], oldIdToCode, codeToNewId))
                        .executeUpdate();
                    customersCopied++;
                }
            }

            // ===== 4) SUPPLIER =====
            int suppliersCopied = 0, suppliersSkipped = 0;
            if (opt.suppliers()) {
                switchCompany(tenantId, sourceCompanyId);
                List<Object[]> srcSup = em.createNativeQuery("""
                    SELECT code, name, tax_id, currency, payment_term_days, status, npwp,
                           supplier_group, default_tax_id, pph_type, pph_rate,
                           bank_name, bank_account_no, bank_account_name,
                           contact_person, phone, email, address, city, ap_account_id
                    FROM md.supplier
                    WHERE tenant_id = :tenantId AND company_id = :compId AND deleted_at IS NULL
                    ORDER BY code
                    """).setParameter("tenantId", tenantId).setParameter("compId", sourceCompanyId)
                      .getResultList();

                switchCompany(tenantId, targetCompanyId);
                Set<String> existingCodes = new HashSet<>();
                for (Object c : em.createNativeQuery(
                        "SELECT code FROM md.supplier WHERE tenant_id = :tenantId AND company_id = :compId AND deleted_at IS NULL")
                    .setParameter("tenantId", tenantId).setParameter("compId", targetCompanyId)
                    .getResultList()) {
                    existingCodes.add(String.valueOf(c));
                }

                for (Object[] r : srcSup) {
                    String code = String.valueOf(r[0]);
                    if (existingCodes.contains(code)) { suppliersSkipped++; continue; } // Skip if exists
                    em.createNativeQuery("""
                        INSERT INTO md.supplier
                        (tenant_id, company_id, code, name, tax_id, currency, payment_term_days,
                         status, npwp, supplier_group, default_tax_id, pph_type, pph_rate,
                         bank_name, bank_account_no, bank_account_name,
                         contact_person, phone, email, address, city, ap_account_id)
                        VALUES (:tenantId, :compId, :code, :name, :taxId, :currency, :payTerm,
                         :status, :npwp, :supGroup, :defaultTaxId, :pphType, :pphRate,
                         :bankName, :bankAccNo, :bankAccName,
                         :contact, :phone, :email, :address, :city, :apAccountId)
                        """)
                        .setParameter("tenantId", tenantId).setParameter("compId", targetCompanyId)
                        .setParameter("code", code).setParameter("name", r[1])
                        .setParameter("taxId", r[2]).setParameter("currency", r[3])
                        .setParameter("payTerm", r[4]).setParameter("status", r[5])
                        .setParameter("npwp", r[6]).setParameter("supGroup", r[7])
                        .setParameter("defaultTaxId", r[8]).setParameter("pphType", r[9])
                        .setParameter("pphRate", toBig(r[10]))
                        .setParameter("bankName", r[11]).setParameter("bankAccNo", r[12])
                        .setParameter("bankAccName", r[13])
                        .setParameter("contact", r[14]).setParameter("phone", r[15])
                        .setParameter("email", r[16]).setParameter("address", r[17])
                        .setParameter("city", r[18])
                        .setParameter("apAccountId", remapCoa(r[19], oldIdToCode, codeToNewId))
                        .executeUpdate();
                    suppliersCopied++;
                }
            }

            return new CopyResult(coaCopied, coaRemapped, accDetCopied, accDetSkipped,
                customersCopied, suppliersCopied, customersSkipped, suppliersSkipped);
        } finally {
            // Kembalikan konteks RLS ke company aktif semula (koneksi yang sama)
            if (originalCompanyId != null) {
                switchCompany(tenantId, originalCompanyId);
            } else {
                em.createNativeQuery("RESET app.company_id").executeUpdate();
            }
        }
    }

    // ===== helpers =====

    private void switchCompany(Long tenantId, Long companyId) {
        em.createNativeQuery("SELECT set_config('app.tenant_id', :t, false)")
            .setParameter("t", String.valueOf(tenantId)).getSingleResult();
        em.createNativeQuery("SELECT set_config('app.company_id', :c, false)")
            .setParameter("c", String.valueOf(companyId)).getSingleResult();
    }

    private Long currentCompanyId() {
        Object v = em.createNativeQuery("SELECT CAST(current_setting('app.company_id', TRUE) AS BIGINT)")
            .getSingleResult();
        return v == null ? null : ((Number) v).longValue();
    }

    /** id COA sumber -> code -> id COA baru milik company tujuan. */
    private static Long remapCoa(Object oldAccountId, Map<Object, String> oldIdToCode,
                                 Map<String, Long> codeToNewId) {
        if (oldAccountId == null) return null;
        String code = oldIdToCode.get(oldAccountId);
        if (code == null) return null;
        return codeToNewId.get(code);
    }

    private static BigDecimal toBig(Object o) {
        return o == null ? null : new BigDecimal(String.valueOf(o));
    }
}
