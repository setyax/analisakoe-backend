-- V65: melengkapi CRUD Sales Return (entity/tabel sudah ada sejak V43).
-- Flyway dinonaktifkan; jalankan manual/idempoten via psql. Jangan jalankan ulang V64.

ALTER TABLE sal.sales_return_hdr
    ADD COLUMN IF NOT EXISTS warehouse_id BIGINT REFERENCES md.warehouse(id);

ALTER TABLE sal.sales_return_hdr
    ADD COLUMN IF NOT EXISTS tax_amount NUMERIC(18,4) DEFAULT 0;

CREATE INDEX IF NOT EXISTS idx_sales_return_ctx
    ON sal.sales_return_hdr (tenant_id, company_id, doc_date DESC);

CREATE INDEX IF NOT EXISTS idx_sales_return_ctx_doc_no
    ON sal.sales_return_hdr (tenant_id, company_id, doc_no);

CREATE INDEX IF NOT EXISTS idx_sales_return_dtl_header
    ON sal.sales_return_dtl (header_id);

INSERT INTO core.permission (code, module, description) VALUES
    ('sal.return.read', 'sal', 'Lihat Retur Penjualan'),
    ('sal.return.write', 'sal', 'Kelola Retur Penjualan')
ON CONFLICT (code) DO NOTHING;

INSERT INTO core.role_permission (role_id, permission_id)
SELECT r.id, p.id
FROM core.role r
JOIN core.permission p ON p.code IN ('sal.return.read', 'sal.return.write')
WHERE r.code IN ('ADMIN', 'MANAGER', 'STAFF')
ON CONFLICT DO NOTHING;

INSERT INTO core.role_permission (role_id, permission_id)
SELECT r.id, p.id
FROM core.role r
JOIN core.permission p ON p.code = 'sal.return.read'
WHERE r.code = 'VIEWER'
ON CONFLICT DO NOTHING;

-- Backfill permission langsung (UiLoginController menggabungkan sumber ini ke sesi UI).
INSERT INTO sys.user_permission (user_id, permission_code)
SELECT DISTINCT ur.user_id, p.code
FROM core.user_role ur
JOIN core.role_permission rp ON rp.role_id = ur.role_id
JOIN core.permission p ON p.id = rp.permission_id
WHERE p.code IN ('sal.return.read', 'sal.return.write')
  AND NOT EXISTS (
      SELECT 1 FROM sys.user_permission up
      WHERE up.user_id = ur.user_id AND up.permission_code = p.code
  );

INSERT INTO core.menu (parent_id, code, name, path, icon, sort_order, is_header, required_permission)
SELECT p.id, 'sal.return', 'Sales Returns', '/ui/sales/returns',
       'corner-up-left', 34, FALSE, 'sal.return.read'
FROM core.menu p
WHERE p.code = 'sales'
ON CONFLICT (code) DO NOTHING;
