-- V78: Kontrol pencegahan anomali standar SAP di level database.
-- (V77 sudah dipakai V77__create_anomaly_resolution.sql)
--
-- 1) CHECK (qty >= 0) pada inv.stock_balance: stok minus mustahil
--    terjadi di level database.
-- 2) Trigger BEFORE UPDATE pada fin.journal_hdr: menolak perubahan
--    status ke 'POSTED' jika SUM(debit) <> SUM(credit) atau baris
--    fin.journal_dtl kosong (prinsip double-entry).
--
-- Jalankan manual via psql sebagai superuser (Flyway disabled):
--   psql -U postgres -d analisakoe -f V78__add_preventive_integrity_constraints.sql

-- ===== 1) Saldo stok tidak boleh negatif =====
-- Tabel inv.stock_balance tidak punya company_id; constraint tetap
-- berlaku global per tenant karena qty fisik tidak boleh negatif.
DO $$
BEGIN
    -- Tolak migrasi bila masih ada data bermasalah: harus dibersihkan
    -- via Stock Adjustment / Recalculate Cost, bukan diam-diam di-clamp.
    IF EXISTS (SELECT 1 FROM inv.stock_balance WHERE qty < 0) THEN
        RAISE EXCEPTION 'inv.stock_balance masih memiliki saldo qty negatif (% baris). Bersihkan dulu via Stock Adjustment/Recalculate Cost sebelum menerapkan constraint.',
            (SELECT count(*) FROM inv.stock_balance WHERE qty < 0);
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint c
        JOIN pg_class t ON t.oid = c.conrelid
        JOIN pg_namespace n ON n.oid = t.relnamespace
        WHERE n.nspname = 'inv' AND t.relname = 'stock_balance'
          AND c.conname = 'chk_stock_balance_qty_nonnegative'
    ) THEN
        ALTER TABLE inv.stock_balance
            ADD CONSTRAINT chk_stock_balance_qty_nonnegative CHECK (qty >= 0);
    END IF;
END $$;

COMMENT ON CONSTRAINT chk_stock_balance_qty_nonnegative ON inv.stock_balance IS
    'SAP preventive control: stok minus mustahil terjadi di level database.';

-- ===== 2) Jurnal POSTED harus seimbang & punya baris detail =====
CREATE OR REPLACE FUNCTION fin.fn_guard_journal_posting()
RETURNS trigger
LANGUAGE plpgsql
AS $$
DECLARE
    v_dtls BIGINT;
    v_debit  NUMERIC(18,4);
    v_credit NUMERIC(18,4);
BEGIN
    -- Hanya berlaku saat status berubah menjadi POSTED
    IF NEW.status = 'POSTED' AND COALESCE(OLD.status,'') IS DISTINCT FROM 'POSTED' THEN
        SELECT count(*),
               COALESCE(sum(debit), 0),
               COALESCE(sum(credit), 0)
          INTO v_dtls, v_debit, v_credit
          FROM fin.journal_dtl
         WHERE header_id = NEW.id;

        IF v_dtls = 0 THEN
            RAISE EXCEPTION 'Jurnal % tidak dapat di-POSTED: tidak memiliki baris detail (fin.journal_dtl kosong).',
                NEW.doc_no;
        END IF;

        IF v_debit <> v_credit THEN
            RAISE EXCEPTION 'Jurnal % tidak dapat di-POSTED: SUM(debit)=% <> SUM(credit)=% (double-entry tidak seimbang).',
                NEW.doc_no, v_debit, v_credit;
        END IF;
    END IF;
    RETURN NEW;
END $$;

DROP TRIGGER IF EXISTS trg_journal_posting_guard ON fin.journal_hdr;
CREATE TRIGGER trg_journal_posting_guard
    BEFORE UPDATE ON fin.journal_hdr
    FOR EACH ROW
    EXECUTE FUNCTION fin.fn_guard_journal_posting();

COMMENT ON FUNCTION fin.fn_guard_journal_posting() IS
    'SAP preventive control: jurnal POSTED wajib seimbang (Dr=Cr) dan memiliki detail.';

GRANT SELECT, INSERT, UPDATE, DELETE ON inv.stock_balance TO analisakoe_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON fin.journal_hdr TO analisakoe_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON fin.journal_dtl TO analisakoe_app;
GRANT EXECUTE ON FUNCTION fin.fn_guard_journal_posting() TO analisakoe_app;
