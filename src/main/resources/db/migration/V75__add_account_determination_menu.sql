-- V75: Fitur UI Account Determination (Automatic Account Determination, seting SAP OBYC).
-- Pola mengikuti V66__investment_crud.sql / V8__add_coa.sql:
-- permission khusus -> role assignment -> backfill sys.user_permission -> menu.
--
-- Jalankan manual via psql sebagai superuser (Flyway disabled):
--   psql -U postgres -d analisakoe -f V75__add_account_determination_menu.sql

-- 1) Permission khusus Account Determination
INSERT INTO core.permission (code, module, description) VALUES
    ('fin.accdet.read',  'fin', 'Lihat Account Determination (OBYC)'),
    ('fin.accdet.write', 'fin', 'Kelola Account Determination (OBYC)')
ON CONFLICT (code) DO NOTHING;

-- 2) Berikan permission ke role: ADMIN/MANAGER/STAFF = read+write, VIEWER = read
INSERT INTO core.role_permission (role_id, permission_id)
SELECT r.id, p.id
FROM core.role r
JOIN core.permission p ON p.code IN ('fin.accdet.read', 'fin.accdet.write')
WHERE r.code IN ('ADMIN', 'MANAGER', 'STAFF')
ON CONFLICT DO NOTHING;

INSERT INTO core.role_permission (role_id, permission_id)
SELECT r.id, p.id
FROM core.role r
JOIN core.permission p ON p.code = 'fin.accdet.read'
WHERE r.code = 'VIEWER'
ON CONFLICT DO NOTHING;

-- 3) Backfill permission langsung untuk sesi UI yang sudah ada (lihat UiLoginController)
INSERT INTO sys.user_permission (user_id, permission_code)
SELECT DISTINCT ur.user_id, p.code
FROM core.user_role ur
JOIN core.role_permission rp ON rp.role_id = ur.role_id
JOIN core.permission p ON p.id = rp.permission_id
WHERE p.code IN ('fin.accdet.read', 'fin.accdet.write')
  AND NOT EXISTS (
      SELECT 1 FROM sys.user_permission up
      WHERE up.user_id = ur.user_id AND up.permission_code = p.code
  );

-- 4) Menu di bawah grup Finance & Accounting (parent code = 'finance'),
--    mengikuti pola V8 (ON CONFLICT code DO NOTHING)
INSERT INTO core.menu (parent_id, code, name, path, icon, sort_order, is_header, required_permission)
SELECT p.id, 'fin.accdet', 'Account Determination', '/ui/finance/account-determination', 'map', 72, FALSE, 'fin.accdet.read'
FROM core.menu p
WHERE p.code = 'finance'
ON CONFLICT (code) DO NOTHING;

-- Kalau menu sudah pernah ditanam (eksekusi awal) pakai fin.coa.read,
-- luruskan ke permission khusus agar kontrol aksesnya mandiri.
UPDATE core.menu SET required_permission = 'fin.accdet.read' WHERE code = 'fin.accdet';
