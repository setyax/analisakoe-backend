-- V81: Warehouse Management standar SAP — Stock Reservation (ATP) & Bin Location.
-- Catatan: nama V79__enhance_warehouse_reservation_and_bin.sql yang diminta
-- sudah terpakai (V79__add_help_menu.sql) -> dipakai V81.
--
-- Jalankan manual via psql sebagai superuser (Flyway disabled):
--   psql -U postgres -d analisakoe -f V81__enhance_warehouse_reservation_and_bin.sql

-- ===== 1) inv.stock_balance: reserved_qty + bin_location =====
ALTER TABLE inv.stock_balance
    ADD COLUMN IF NOT EXISTS reserved_qty NUMERIC(18,4) NOT NULL DEFAULT 0;
ALTER TABLE inv.stock_balance
    ADD COLUMN IF NOT EXISTS bin_location VARCHAR(50);

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint c
        JOIN pg_class t ON t.oid = c.conrelid
        JOIN pg_namespace n ON n.oid = t.relnamespace
        WHERE n.nspname = 'inv' AND t.relname = 'stock_balance'
          AND c.conname = 'chk_stock_balance_reserved_nonnegative'
    ) THEN
        ALTER TABLE inv.stock_balance
            ADD CONSTRAINT chk_stock_balance_reserved_nonnegative CHECK (reserved_qty >= 0);
    END IF;
END $$;

COMMENT ON COLUMN inv.stock_balance.reserved_qty IS
    'SAP ATP: kuantitas yang sudah di-commit ke Delivery Order (DRAFT/OPEN) belum dikirim.';

COMMENT ON COLUMN inv.stock_balance.bin_location IS
    'Lokasi rak/bin default item pada gudang tersebut.';

-- ===== 2) inv.stock_movement: bin_location =====
ALTER TABLE inv.stock_movement
    ADD COLUMN IF NOT EXISTS bin_location VARCHAR(50);

COMMENT ON COLUMN inv.stock_movement.bin_location IS
    'Lokasi rak/bin saat pergerakan stok terjadi.';

-- ===== 3) GRANT =====
GRANT SELECT, INSERT, UPDATE, DELETE ON inv.stock_balance TO analisakoe_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON inv.stock_movement TO analisakoe_app;
