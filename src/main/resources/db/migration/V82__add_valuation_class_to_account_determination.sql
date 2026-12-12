-- V82: Account Determination mendukung Valuation Class (ala SAP OBYC & VKOA).
-- Nomor V82: versi terakhir sebelumnya adalah V81 (warehouse reservation).
--
-- Jalankan manual via psql sebagai superuser (Flyway disabled):
--   psql -U postgres -d analisakoe -f V82__add_valuation_class_to_account_determination.sql

-- ===== 1) fin.account_determination: valuation_class + unique constraint baru =====
ALTER TABLE fin.account_determination
    ADD COLUMN IF NOT EXISTS valuation_class VARCHAR(30) NOT NULL DEFAULT 'DEFAULT';

ALTER TABLE fin.account_determination
    DROP CONSTRAINT IF EXISTS uq_account_determination;

ALTER TABLE fin.account_determination
    ADD CONSTRAINT uq_account_determination
    UNIQUE (tenant_id, company_id, trx_key, account_role, valuation_class);

COMMENT ON COLUMN fin.account_determination.valuation_class IS
    'Valuation Class item (ala SAP OBYC). DEFAULT = fallback bila tidak ada aturan spesifik.';

-- ===== 2) md.item_category: default valuation_class per kategori =====
ALTER TABLE md.item_category
    ADD COLUMN IF NOT EXISTS valuation_class VARCHAR(30) NOT NULL DEFAULT 'DEFAULT';

-- (md.item.valuation_class sudah ada sebelumnya — tidak diubah.)

-- ===== 3) md.customer: account_group (ala VKOA account determination) =====
ALTER TABLE md.customer
    ADD COLUMN IF NOT EXISTS account_group VARCHAR(30) NOT NULL DEFAULT 'DEFAULT';

COMMENT ON COLUMN md.customer.account_group IS
    'Account Group customer (ala SAP VKOA) untuk penentuan akun AR/pendapatan spesifik.';

-- ===== 4) GRANT =====
GRANT SELECT, INSERT, UPDATE, DELETE ON fin.account_determination TO analisakoe_app;
GRANT SELECT, INSERT, UPDATE ON md.item_category TO analisakoe_app;
GRANT SELECT, INSERT, UPDATE ON md.customer TO analisakoe_app;
