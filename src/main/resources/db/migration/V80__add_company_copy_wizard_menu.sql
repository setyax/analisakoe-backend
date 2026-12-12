-- V80: Menu "Copy Setup Company" (wizard salin setup antar company,
-- seting SAP Copy Company) di bawah grup Administration (core.menu code='admin').
-- Catatan: nama V78__add_company_copy_wizard_menu.sql yang diminta sudah
-- terpakai (V78__add_preventive_integrity_constraints.sql) -> dipakai V80.
--
-- Jalankan manual via psql sebagai superuser (Flyway disabled):
--   psql -U postgres -d analisakoe -f V80__add_company_copy_wizard_menu.sql

-- 1) Permission wizard (khusus ADMIN)
INSERT INTO core.permission (code, module, description) VALUES
    ('admin.company.read',  'admin', 'Lihat Company & Setup'),
    ('admin.company.write', 'admin', 'Kelola Company & Copy Setup Antar Company')
ON CONFLICT (code) DO NOTHING;

-- 2) Role: hanya ADMIN
INSERT INTO core.role_permission (role_id, permission_id)
SELECT r.id, p.id
FROM core.role r
JOIN core.permission p ON p.code IN ('admin.company.read', 'admin.company.write')
WHERE r.code = 'ADMIN'
ON CONFLICT DO NOTHING;

-- 3) Backfill permission sesi UI yang sudah ada (lihat UiLoginController)
INSERT INTO sys.user_permission (user_id, permission_code)
SELECT DISTINCT ur.user_id, p.code
FROM core.user_role ur
JOIN core.role_permission rp ON rp.role_id = ur.role_id
JOIN core.permission p ON p.id = rp.permission_id
WHERE p.code IN ('admin.company.read', 'admin.company.write')
  AND NOT EXISTS (
      SELECT 1 FROM sys.user_permission up
      WHERE up.user_id = ur.user_id AND up.permission_code = p.code
  );

-- 4) Menu di bawah grup Administration (parent code = 'admin')
INSERT INTO core.menu (parent_id, code, name, path, icon, sort_order, is_header, required_permission)
SELECT p.id, 'admin.companycopy', 'Copy Setup Company', '/ui/admin/company-copy-wizard', 'clone', 10, FALSE, 'admin.company.read'
FROM core.menu p
WHERE p.code = 'admin'
ON CONFLICT (code) DO NOTHING;

-- 5) GRANT tabel yang disalin wizard ke analisakoe_app (idempoten)
GRANT SELECT, INSERT, UPDATE, DELETE ON fin.chart_of_account TO analisakoe_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON fin.account_determination TO analisakoe_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON md.customer TO analisakoe_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON md.supplier TO analisakoe_app;
