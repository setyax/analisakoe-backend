-- V72: Automatic Account Determination (seting ala SAP OBYC).
-- Menerjemahkan (module, trx_key, account_role) -> kode COA per tenant/company,
-- sehingga service layer tidak lagi memakai kode akun hardcode.
--
-- Jalankan manual via psql sebagai superuser (pola V68/V69):
--   psql -U postgres -d analisakoe -f V72__create_account_determination.sql

-- Idempoten untuk eksekusi manual ulang (Flyway menjalankan file ini sekali)
DROP TABLE IF EXISTS fin.account_determination CASCADE;

-- ============================================================
-- 1. TABEL
-- ============================================================
CREATE TABLE fin.account_determination (
    id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id     bigint      NOT NULL,
    company_id    bigint      NOT NULL,
    module        varchar(20) NOT NULL,   -- kelompok modul: FI, MM, ...
    trx_key       varchar(50) NOT NULL,   -- event jurnal: AR_COLLECT, AP_PAY, GRN, ...
    account_role  varchar(30) NOT NULL,   -- peran akun dalam event: BANK, AR, AP, GR_IR_CLEARING, ...
    account_code  varchar(30) NOT NULL,   -- kode COA milik tenant+company yang sama
    is_active     boolean     NOT NULL DEFAULT true,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz,
    created_by    bigint,
    updated_by    bigint,
    CONSTRAINT uq_account_determination
        UNIQUE (tenant_id, company_id, trx_key, account_role),
    CONSTRAINT ck_accdet_nonblank
        CHECK (btrim(module) <> '' AND btrim(trx_key) <> ''
           AND btrim(account_role) <> '' AND btrim(account_code) <> '')
);

CREATE INDEX idx_accdet_lookup
    ON fin.account_determination (tenant_id, company_id, trx_key)
    WHERE is_active;

-- ============================================================
-- 2. KUNCI FK: COA unik per (tenant, company, code)
-- ============================================================
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint
                   WHERE conname = 'uq_coa_tenant_company_code'
                     AND conrelid = 'fin.chart_of_account'::regclass) THEN
        CREATE UNIQUE INDEX IF NOT EXISTS uq_coa_tenant_company_code
            ON fin.chart_of_account (tenant_id, company_id, code);
    END IF;
END $$;

ALTER TABLE fin.account_determination
    ADD CONSTRAINT fk_accdet_coa
    FOREIGN KEY (tenant_id, company_id, account_code)
    REFERENCES fin.chart_of_account (tenant_id, company_id, code)
    ON UPDATE CASCADE;
    -- ON DELETE RESTRICT (default): config tidak bisa hilang diam-diam

-- ============================================================
-- 3. RLS (pola identik V68/V69: app.tenant_id / app.company_id)
-- ============================================================
ALTER TABLE fin.account_determination ENABLE ROW LEVEL SECURITY;
ALTER TABLE fin.account_determination FORCE  ROW LEVEL SECURITY;

DROP POLICY IF EXISTS account_determination_rls ON fin.account_determination;
CREATE POLICY account_determination_rls ON fin.account_determination
    USING      (tenant_id  = NULLIF(current_setting('app.tenant_id',  true), '')::bigint
            AND company_id = NULLIF(current_setting('app.company_id', true), '')::bigint)
    WITH CHECK (tenant_id  = NULLIF(current_setting('app.tenant_id',  true), '')::bigint
            AND company_id = NULLIF(current_setting('app.company_id', true), '')::bigint);

-- ============================================================
-- 4a. COA MM yang belum ada: GR/IR Clearing versi MM (2102)
--     dan PPN Masukan (1105). Dibuat per company yang sudah
--     memiliki COA GR/IR 2105 (proksi: company aktif purchasing).
-- ============================================================
INSERT INTO fin.chart_of_account
    (tenant_id, company_id, code, name, account_type, is_header, status, created_at)
SELECT c.tenant_id, c.company_id, m.code, m.name, m.account_type, false, 'ACTIVE', now()
FROM (SELECT DISTINCT tenant_id, company_id FROM fin.chart_of_account
      WHERE code = '2105' AND status = 'ACTIVE') c
CROSS JOIN (VALUES
    ('2102', 'GR/IR Clearing (MM)', 'LIABILITY'),
    ('1105', 'PPN Masukan',         'ASSET')
) AS m(code, name, account_type)
WHERE NOT EXISTS (
    SELECT 1 FROM fin.chart_of_account x
    WHERE x.tenant_id = c.tenant_id AND x.company_id = c.company_id AND x.code = m.code)
ON CONFLICT DO NOTHING;

-- ============================================================
-- 4b. SEED DEFAULT
--    Menanam mapping dari kode yang saat ini di-hardcode di:
--    FinanceService, FixedAssetService, InvestmentRevaluationService,
--    NoteService, CashAdvanceService (module FI), dan persiapan MM
--    (GR_IR_CLEARING 2102, PPN_MASUKAN 1105).
--    Hanya menanam baris bila COA-nya ada & aktif di company tersebut
--    (fail-safe: event tanpa mapping akan ditolak, bukan posting
--    ke akun salah diam-diam).
-- ============================================================
INSERT INTO fin.account_determination
    (tenant_id, company_id, module, trx_key, account_role, account_code)
SELECT co.tenant_id, co.company_id,
       m.module, m.trx_key, m.account_role, m.account_code
FROM (SELECT DISTINCT tenant_id, company_id FROM fin.chart_of_account) co
CROSS JOIN (VALUES
    -- ===================== MODULE FI =====================
    -- FinanceService: AR Collection
    ('FI','AR_COLLECT','BANK','1102'),
    ('FI','AR_COLLECT','AR','1201'),
    -- FinanceService: unpost AR (journal_type tetap 'REVERSE')
    ('FI','AR_COLLECT_REVERSAL','AR','1201'),
    ('FI','AR_COLLECT_REVERSAL','BANK','1102'),
    -- FinanceService: AP Payment
    ('FI','AP_PAY','AP','2101'),
    ('FI','AP_PAY','BANK','1102'),
    -- FinanceService: unpost AP (journal_type tetap 'REVERSE')
    ('FI','AP_PAYMENT_REVERSAL','BANK','1102'),
    ('FI','AP_PAYMENT_REVERSAL','AP','2101'),
    -- FixedAssetService: kapitalisasi aset
    ('FI','ASSET_CAP','ASSET_COST','1404'),
    ('FI','ASSET_CAP','AP','2101'),
    -- FixedAssetService: depresiasi bulanan
    ('FI','DEPR','DEPR_EXPENSE','6199'),
    ('FI','DEPR','ACCUM_DEPR','1491'),
    -- InvestmentRevaluationService: PSAK 113 FVTPL
    ('FI','FVTPL_GAIN','INVESTMENT','1104'),
    ('FI','FVTPL_GAIN','FV_GAIN','8101'),
    ('FI','FVTPL_LOSS','FV_LOSS','8102'),
    ('FI','FVTPL_LOSS','INVESTMENT','1104'),
    -- NoteService: Debit/Credit Note
    ('FI','AR_DN','AR','1201'),
    ('FI','AR_DN','OTHER_INCOME','4103'),
    ('FI','AR_CN','SALES_DISCOUNT','4102'),
    ('FI','AR_CN','AR','1201'),
    ('FI','AP_DN','AP','2101'),
    ('FI','AP_DN','INVENTORY','1301'),
    ('FI','AP_CN','MISC_EXPENSE','6198'),
    ('FI','AP_CN','AP','2101'),
    -- CashAdvanceService: pencairan kas bon & LPJ
    ('FI','CASH_ADVANCE','EMPLOYEE_RECEIVABLE','1103'),
    ('FI','CASH_ADVANCE','BANK','1102'),
    ('FI','LPJ','TRAVEL_EXPENSE','6104'),
    ('FI','LPJ','BANK','1102'),
    ('FI','LPJ','EMPLOYEE_RECEIVABLE','1103'),
    -- ===================== MODULE MM =====================
    -- Posting GRN (confirm): Debit INVENTORY, Kredit GR_IR_CLEARING
    ('MM','GRN','INVENTORY','1301'),
    ('MM','GRN','GR_IR_CLEARING','2102'),
    -- Posting AP Invoice: Debit GR_IR_CLEARING + PPN_MASUKAN, Kredit AP
    ('MM','AP_INVOICE','GR_IR_CLEARING','2102'),
    ('MM','AP_INVOICE','PPN_MASUKAN','1105'),
    ('MM','AP_INVOICE','AP','2101'),
    -- Reversal unconfirm GRN: Debit GR_IR_CLEARING, Kredit INVENTORY
    ('MM','GRN_REVERSAL','GR_IR_CLEARING','2102'),
    ('MM','GRN_REVERSAL','INVENTORY','1301'),
    -- Reversal void GRN: Debit GR_IR_CLEARING, Kredit INVENTORY
    ('MM','GRN_VOID','GR_IR_CLEARING','2102'),
    ('MM','GRN_VOID','INVENTORY','1301'),
    -- Reversal unpost/void AP Invoice: Debit AP, Kredit GR_IR_CLEARING + PPN_MASUKAN
    ('MM','AP_INVOICE_REVERSAL','AP','2101'),
    ('MM','AP_INVOICE_REVERSAL','GR_IR_CLEARING','2102'),
    ('MM','AP_INVOICE_REVERSAL','PPN_MASUKAN','1105'),
    ('MM','AP_INVOICE_VOID','AP','2101'),
    ('MM','AP_INVOICE_VOID','GR_IR_CLEARING','2102'),
    ('MM','AP_INVOICE_VOID','PPN_MASUKAN','1105')
) AS m(module, trx_key, account_role, account_code)
JOIN fin.chart_of_account c
  ON c.tenant_id = co.tenant_id
 AND c.company_id = co.company_id
 AND c.code = m.account_code
 AND c.status = 'ACTIVE' AND c.is_header = false
ON CONFLICT (tenant_id, company_id, trx_key, account_role) DO NOTHING;

GRANT SELECT, INSERT, UPDATE, DELETE ON fin.account_determination TO analisakoe_app;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA fin TO analisakoe_app;

