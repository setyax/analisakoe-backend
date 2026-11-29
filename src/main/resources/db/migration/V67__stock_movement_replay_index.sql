-- V67: indeks replay stok untuk recalculate per item/periode.
-- Flyway disabled -> jalankan manual di luar transaksi (CONCURRENTLY).
-- Scope utama inv.stock_movement adalah tenant_id + warehouse_id (tanpa company_id).

CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_stock_movement_replay
    ON inv.stock_movement (tenant_id, warehouse_id, item_id, movement_date, id);
