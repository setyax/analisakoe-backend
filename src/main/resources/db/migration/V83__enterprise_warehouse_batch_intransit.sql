-- V83: Enterprise Warehouse Management — FEFO Batch/Expiry, In-Transit Transfer,
-- dan Picking List (standar SAP WM).
-- Nomor V83: versi terakhir sebelumnya adalah V82 (valuation class).
--
-- Jalankan manual via psql sebagai superuser (Flyway disabled):
--   psql -U postgres -d analisakoe -f V83__enterprise_warehouse_batch_intransit.sql

-- ===== 1) inv.stock_batch: saldo stok per batch =====
CREATE TABLE IF NOT EXISTS inv.stock_batch (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id    BIGINT NOT NULL,
    company_id   BIGINT NOT NULL,
    warehouse_id BIGINT NOT NULL,
    item_id      BIGINT NOT NULL,
    batch_no     VARCHAR(50) NOT NULL,
    expired_date DATE,
    bin_location VARCHAR(50),
    qty          NUMERIC(18,4) NOT NULL DEFAULT 0,
    reserved_qty NUMERIC(18,4) NOT NULL DEFAULT 0,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at   TIMESTAMPTZ,
    CONSTRAINT uq_stock_batch UNIQUE (tenant_id, company_id, warehouse_id, item_id, batch_no),
    CONSTRAINT chk_stock_batch_qty_nonnegative CHECK (qty >= 0),
    CONSTRAINT chk_stock_batch_reserved_nonnegative CHECK (reserved_qty >= 0)
);
CREATE INDEX IF NOT EXISTS idx_stock_batch_fefo
    ON inv.stock_batch (tenant_id, company_id, warehouse_id, item_id, expired_date ASC NULLS LAST, id ASC);

COMMENT ON TABLE inv.stock_batch IS
    'SAP WM: saldo stok per batch. Pemakaian memakai FEFO (First Expired First Out).';

-- ===== 2) Batch tracking pada dokumen & pergerakan =====
ALTER TABLE pur.grn_dtl
    ADD COLUMN IF NOT EXISTS batch_no VARCHAR(50),
    ADD COLUMN IF NOT EXISTS expired_date DATE;

ALTER TABLE inv.stock_movement
    ADD COLUMN IF NOT EXISTS batch_no VARCHAR(50),
    ADD COLUMN IF NOT EXISTS expired_date DATE;

-- ===== 3) In-transit untuk transfer 2-langkah =====
ALTER TABLE inv.stock_balance
    ADD COLUMN IF NOT EXISTS in_transit_qty NUMERIC(18,4) NOT NULL DEFAULT 0;

ALTER TABLE inv.stock_transfer_hdr
    ADD COLUMN IF NOT EXISTS shipped_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS received_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS received_by BIGINT;

ALTER TABLE inv.stock_transfer_dtl
    ADD COLUMN IF NOT EXISTS transferred_cost NUMERIC(18,4);

COMMENT ON COLUMN inv.stock_balance.in_transit_qty IS
    'SAP WM: stok dalam perjalanan antar gudang (sudah keluar dari gudang asal, belum diterima gudang tujuan).';

-- ===== 4) GRANT =====
GRANT SELECT, INSERT, UPDATE, DELETE ON inv.stock_batch TO analisakoe_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON inv.stock_movement TO analisakoe_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON inv.stock_balance TO analisakoe_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON inv.stock_transfer_hdr TO analisakoe_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON inv.stock_transfer_dtl TO analisakoe_app;

-- ===== 5) RLS policy stock_batch =====
ALTER TABLE inv.stock_batch ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS stock_batch_tenant_isolation ON inv.stock_batch;
CREATE POLICY stock_batch_tenant_isolation ON inv.stock_batch
    USING (tenant_id = CAST(current_setting('app.tenant_id', TRUE) AS BIGINT)
       AND company_id = CAST(current_setting('app.company_id', TRUE) AS BIGINT));
