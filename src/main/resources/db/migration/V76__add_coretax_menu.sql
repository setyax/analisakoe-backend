-- V76: Fitur UI Coretax XML & PJAP (e-Faktur).
-- Pola mengikuti V75__add_account_determination_menu.sql (dan V66):
-- permission khusus -> role assignment -> backfill sys.user_permission -> menu.
--
-- Jalankan manual via psql sebagai superuser (Flyway disabled):
--   psql -U postgres -d analisakoe -f V76__add_coretax_menu.sql

-- 1) Permission khusus Coretax e-Faktur
INSERT INTO core.permission (code, module, description) VALUES
    ('tax.coretax.read',   'tax', 'Lihat Coretax e-Faktur'),
    ('tax.coretax.submit', 'tax', 'Kirim e-Faktur ke PJAP/Coretax')
ON CONFLICT (code) DO NOTHING;

-- 2) Berikan permission ke role:
--    ADMIN/MANAGER = read + submit, STAFF/VIEWER = read saja
INSERT INTO core.role_permission (role_id, permission_id)
SELECT r.id, p.id
FROM core.role r
JOIN core.permission p ON p.code IN ('tax.coretax.read', 'tax.coretax.submit')
WHERE r.code IN ('ADMIN', 'MANAGER')
ON CONFLICT DO NOTHING;

INSERT INTO core.role_permission (role_id, permission_id)
SELECT r.id, p.id
FROM core.role r
JOIN core.permission p ON p.code = 'tax.coretax.read'
WHERE r.code IN ('STAFF', 'VIEWER')
ON CONFLICT DO NOTHING;

-- 3) Backfill permission langsung untuk sesi UI yang sudah ada (lihat UiLoginController)
INSERT INTO sys.user_permission (user_id, permission_code)
SELECT DISTINCT ur.user_id, p.code
FROM core.user_role ur
JOIN core.role_permission rp ON rp.role_id = ur.role_id
JOIN core.permission p ON p.id = rp.permission_id
WHERE p.code IN ('tax.coretax.read', 'tax.coretax.submit')
  AND NOT EXISTS (
      SELECT 1 FROM sys.user_permission up
      WHERE up.user_id = ur.user_id AND up.permission_code = p.code
  );

-- 4) Menu di bawah grup Finance & Accounting (parent code = 'finance')
INSERT INTO core.menu (parent_id, code, name, path, icon, sort_order, is_header, required_permission)
SELECT p.id, 'tax.coretax', 'Coretax e-Faktur', '/ui/tax/coretax', 'file-text', 73, FALSE, 'tax.coretax.read'
FROM core.menu p
WHERE p.code = 'finance'
ON CONFLICT (code) DO NOTHING;
