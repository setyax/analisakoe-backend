package id.analisakoe.fin.entity;

import jakarta.persistence.*;
import java.time.OffsetDateTime;

/**
 * Automatic Account Determination (seting ala SAP OBYC).
 * Menerjemahkan (module, trx_key, account_role) -> kode COA per tenant/company,
 * sehingga service layer tidak lagi memakai kode akun literal.
 */
@Entity
@Table(name = "account_determination", schema = "fin",
       uniqueConstraints = @UniqueConstraint(name = "uq_account_determination",
           columnNames = {"tenant_id", "company_id", "trx_key", "account_role", "valuation_class"}))
public class AccountDetermination {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "tenant_id", nullable = false)
    private Long tenantId;

    @Column(name = "company_id", nullable = false)
    private Long companyId;

    /** Kelompok modul: FI, MM, dst. */
    @Column(nullable = false, length = 20)
    private String module;

    /** Event jurnal: AR_COLLECT, AP_PAY, GRN, AP_INVOICE, dst. */
    @Column(name = "trx_key", nullable = false, length = 50)
    private String trxKey;

    /** Peran akun dalam event: BANK, AR, AP, GR_IR_CLEARING, PPN_MASUKAN, dst. */
    @Column(name = "account_role", nullable = false, length = 30)
    private String accountRole;

    /** Kode COA milik tenant+company yang sama (FK ke fin.chart_of_account). */
    @Column(name = "account_code", nullable = false, length = 30)
    private String accountCode;

    /** Valuation Class (ala SAP OBYC): item spesifik; DEFAULT = fallback. */
    @Column(name = "valuation_class", nullable = false, length = 30)
    private String valuationClass = "DEFAULT";

    @Column(name = "is_active", nullable = false)
    private Boolean isActive = true;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @Column(name = "updated_at")
    private OffsetDateTime updatedAt;

    @Column(name = "created_by")
    private Long createdBy;

    @Column(name = "updated_by")
    private Long updatedBy;

    @PrePersist
    void onCreate() {
        if (createdAt == null) createdAt = OffsetDateTime.now();
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = OffsetDateTime.now();
    }

    public Long getId() { return id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long v) { this.tenantId = v; }
    public Long getCompanyId() { return companyId; }
    public void setCompanyId(Long v) { this.companyId = v; }
    public String getModule() { return module; }
    public void setModule(String v) { this.module = v; }
    public String getTrxKey() { return trxKey; }
    public void setTrxKey(String v) { this.trxKey = v; }
    public String getAccountRole() { return accountRole; }
    public void setAccountRole(String v) { this.accountRole = v; }
    public String getAccountCode() { return accountCode; }
    public void setAccountCode(String v) { this.accountCode = v; }
    public String getValuationClass() { return valuationClass; }
    public void setValuationClass(String v) { this.valuationClass = v; }
    public Boolean getIsActive() { return isActive; }
    public void setIsActive(Boolean v) { this.isActive = v; }
    public OffsetDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(OffsetDateTime v) { this.createdAt = v; }
    public OffsetDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(OffsetDateTime v) { this.updatedAt = v; }
    public Long getCreatedBy() { return createdBy; }
    public void setCreatedBy(Long v) { this.createdBy = v; }
    public Long getUpdatedBy() { return updatedBy; }
    public void setUpdatedBy(Long v) { this.updatedBy = v; }
}
