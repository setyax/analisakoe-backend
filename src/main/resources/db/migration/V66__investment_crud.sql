-- V66: CRUD Investasi + pengikatan aksi revaluasi yang sudah ada (V41).
-- Tabel fin.investment sudah dibuat V41; Flyway disabled -> jalankan manual/idempoten via psql.

CREATE INDEX IF NOT EXISTS idx_investment_ctx
    ON fin.investment (tenant_id, company_id, code);

CREATE INDEX IF NOT EXISTS idx_investment_ctx_status
    ON fin.investment (tenant_id, company_id, status);

INSERT INTO core.permission (code, module, description) VALUES
    ('fin.investment.read', 'fin', 'Lihat Investasi'),
    ('fin.investment.write', 'fin', 'Kelola Investasi')
ON CONFLICT (code) DO NOTHING;

INSERT INTO core.role_permission (role_id, permission_id)
SELECT r.id, p.id
FROM core.role r
JOIN core.permission p ON p.code IN ('fin.investment.read', 'fin.investment.write')
WHERE r.code IN ('ADMIN', 'MANAGER', 'STAFF')
ON CONFLICT DO NOTHING;

INSERT INTO core.role_permission (role_id, permission_id)
SELECT r.id, p.id
FROM core.role r
JOIN core.permission p ON p.code = 'fin.investment.read'
WHERE r.code = 'VIEWER'
ON CONFLICT DO NOTHING;

-- Backfill permission langsung untuk sesi UI (lihat UiLoginController).
INSERT INTO sys.user_permission (user_id, permission_code)
SELECT DISTINCT ur.user_id, p.code
FROM core.user_role ur
JOIN core.role_permission rp ON rp.role_id = ur.role_id
JOIN core.permission p ON p.id = rp.permission_id
WHERE p.code IN ('fin.investment.read', 'fin.investment.write')
  AND NOT EXISTS (
      SELECT 1 FROM sys.user_permission up
      WHERE up.user_id = ur.user_id AND up.permission_code = p.code
  );

INSERT INTO core.menu (parent_id, code, name, path, icon, sort_order, is_header, required_permission)
SELECT p.id, 'fin.investment', 'Investments', '/ui/finance/investments',
       'chart-line', 70.5, FALSE, 'fin.investment.read'
FROM core.menu p
WHERE p.code = 'finance'
ON CONFLICT (code) DO NOTHING;
