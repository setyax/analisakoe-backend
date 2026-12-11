-- V73: Pelengkapan seed account determination (SAP OBYC) untuk SD, INV,
-- dan Note Reversal, plus GRANT role aplikasi.
--
-- Latar: V72 membuat fin.account_determination + seed FI/MM inti.
-- Migrasi ini menambah:
--   - Module SD : COGS, COGS_REVERSAL, SALES, SALES_REVERSAL,
--                 SALES_RETURN, SALES_RETURN_REVERSE
--   - Module MM : INV_ADJ_DB, INV_ADJ_CR
--   - Module FI : AR_DN_REVERSAL, AR_CN_REVERSAL, AP_DN_REVERSAL,
--                 AP_CN_REVERSAL (pembalik unpost Note — immutability FI)
--   - GRANT DML ke analisakoe_app (tabel baru di V72 belum ter-GRANT
--     oleh loop V68 yang hanya mencakup tabel yang sudah ada).
--
-- Jalankan manual via psql sebagai superuser (pola V68/V69):
--   psql -U postgres -d analisakoe -f V73__complete_sd_inv_note_account_determination.sql

-- ============================================================
-- 1. SEED SD + MM(INV ADJ) + FI(Note Reversal)
--    Hanya menanam baris bila COA-nya ada & aktif di company
--    tersebut (fail-safe, pola V72).
-- ============================================================
INSERT INTO fin.account_determination
    (tenant_id, company_id, module, trx_key, account_role, account_code)
SELECT co.tenant_id, co.company_id,
       m.module, m.trx_key, m.account_role, m.account_code
FROM (SELECT DISTINCT tenant_id, company_id FROM fin.chart_of_account) co
CROSS JOIN (VALUES
    -- ========== MODULE SD ==========
    -- DeliveryOrderService: posting HPP saat barang keluar (Goods Issue)
    ('SD','COGS','COGS','5101'),
    ('SD','COGS','INVENTORY','1301'),
    -- DeliveryOrderService: reversal DO yang dikembalikan
    ('SD','COGS_REVERSAL','INVENTORY','1301'),
    ('SD','COGS_REVERSAL','COGS','5101'),
    -- SalesDeliveryService: posting Sales Invoice
    -- Dr AR (DPP+PPN) / Cr Pendapatan (DPP) / Cr PPN Keluaran (PPN)
    ('SD','SALES','AR','1201'),
    ('SD','SALES','SALES_REV','4101'),
    ('SD','SALES','PPN_KELUARAN','2201'),
    -- SalesDeliveryService: reversal (void/unpost) Sales Invoice
    ('SD','SALES_REVERSAL','SALES_REV','4101'),
    ('SD','SALES_REVERSAL','PPN_KELUARAN','2201'),
    ('SD','SALES_REVERSAL','AR','1201'),
    -- SalesReturnService: retur penjualan
    ('SD','SALES_RETURN','SALES_RETURN','4102'),
    ('SD','SALES_RETURN','PPN_KELUARAN','2201'),
    ('SD','SALES_RETURN','AR','1201'),
    -- SalesReturnService: reversal retur
    ('SD','SALES_RETURN_REVERSE','AR','1201'),
    ('SD','SALES_RETURN_REVERSE','SALES_RETURN','4102'),
    ('SD','SALES_RETURN_REVERSE','PPN_KELUARAN','2201'),
    -- ========== MODULE MM (Inventory Adjustment) ==========
    ('MM','INV_ADJ_DB','INVENTORY','1301'),
    ('MM','INV_ADJ_DB','INV_GAIN','8103'),
    ('MM','INV_ADJ_CR','INV_LOSS','6197'),
    ('MM','INV_ADJ_CR','INVENTORY','1301'),
    -- ========== MODULE FI (Note Reversal) ==========
    -- Posting: Dr AR / Cr OTHER_INCOME  -> reversal: Dr OTHER_INCOME / Cr AR
    ('FI','AR_DN_REVERSAL','OTHER_INCOME','4103'),
    ('FI','AR_DN_REVERSAL','AR','1201'),
    -- Posting: Dr SALES_DISCOUNT / Cr AR -> reversal: Dr AR / Cr SALES_DISCOUNT
    ('FI','AR_CN_REVERSAL','AR','1201'),
    ('FI','AR_CN_REVERSAL','SALES_DISCOUNT','4102'),
    -- Posting: Dr AP / Cr INVENTORY      -> reversal: Dr INVENTORY / Cr AP
    ('FI','AP_DN_REVERSAL','INVENTORY','1301'),
    ('FI','AP_DN_REVERSAL','AP','2101'),
    -- Posting: Dr MISC_EXPENSE / Cr AP   -> reversal: Dr AP / Cr MISC_EXPENSE
    ('FI','AP_CN_REVERSAL','AP','2101'),
    ('FI','AP_CN_REVERSAL','MISC_EXPENSE','6198')
) AS m(module, trx_key, account_role, account_code)
JOIN fin.chart_of_account c
  ON c.tenant_id = co.tenant_id
 AND c.company_id = co.company_id
 AND c.code = m.account_code
 AND c.status = 'ACTIVE' AND c.is_header = false
ON CONFLICT (tenant_id, company_id, trx_key, account_role) DO NOTHING;

-- ============================================================
-- 2. GRANT role aplikasi (tabel baru V72 tidak tercakup
--    GRANT ALL TABLES di V68 yang berlaku saat itu)
-- ============================================================
GRANT SELECT, INSERT, UPDATE, DELETE ON fin.account_determination TO analisakoe_app;
