-- V74: Pelengkapan seed account determination (SAP OBYC) terakhir:
-- Module HR (Payroll) dan Module MM (Purchase Return), plus GRANT
-- role aplikasi (idempoten).
--
-- Jalankan manual via psql sebagai superuser (pola V68/V69):
--   psql -U postgres -d analisakoe -f V74__complete_hr_and_purchase_return_account_determination.sql

-- ============================================================
-- 1. SEED HR + MM (Purchase Return)
--    Hanya menanam baris bila COA-nya ada & aktif di company
--    tersebut (fail-safe, pola V72/V73).
-- ============================================================
INSERT INTO fin.account_determination
    (tenant_id, company_id, module, trx_key, account_role, account_code)
SELECT co.tenant_id, co.company_id,
       m.module, m.trx_key, m.account_role, m.account_code
FROM (SELECT DISTINCT tenant_id, company_id FROM fin.chart_of_account) co
CROSS JOIN (VALUES
    -- ========== MODULE HR ==========
    -- PayrollService: posting payroll bulanan
    -- Dr Beban Gaji (gross) / Cr Hutang PPh 21 (pajak) / Cr Hutang Gaji (net)
    ('HR','PAYROLL','SALARY_EXPENSE','6105'),
    ('HR','PAYROLL','PPH21_PAYABLE','2204'),
    ('HR','PAYROLL','SALARY_PAYABLE','2203'),
    -- ========== MODULE MM (Purchase Return) ==========
    -- PurchaseReturnService & UiPurchaseReturnController: retur pembelian
    -- Dr AP (total) / Cr Retur Pembelian (DPP) + Cr PPN Masukan (pajak)
    ('MM','PURCHASE_RETURN','AP','2101'),
    ('MM','PURCHASE_RETURN','PURCHASE_RETURN','5102'),
    ('MM','PURCHASE_RETURN','INVENTORY','1301'),
    ('MM','PURCHASE_RETURN','PPN_MASUKAN','1105'),
    -- Reversal retur pembelian (UiPurchaseReturnController)
    ('MM','PURCHASE_RETURN_REVERSAL','AP','2101'),
    ('MM','PURCHASE_RETURN_REVERSAL','PURCHASE_RETURN','5102'),
    ('MM','PURCHASE_RETURN_REVERSAL','INVENTORY','1301'),
    ('MM','PURCHASE_RETURN_REVERSAL','PPN_MASUKAN','1105')
) AS m(module, trx_key, account_role, account_code)
JOIN fin.chart_of_account c
  ON c.tenant_id = co.tenant_id
 AND c.company_id = co.company_id
 AND c.code = m.account_code
 AND c.status = 'ACTIVE' AND c.is_header = false
ON CONFLICT (tenant_id, company_id, trx_key, account_role) DO NOTHING;

-- ============================================================
-- 2. GRANT role aplikasi (idempoten)
-- ============================================================
GRANT SELECT, INSERT, UPDATE, DELETE ON fin.account_determination TO analisakoe_app;
