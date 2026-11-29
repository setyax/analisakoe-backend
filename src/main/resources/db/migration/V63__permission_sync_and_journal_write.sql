-- V63: sinkronisasi permission UI (sys.user_permission) dengan permission peran (core.role_permission)
-- dan penambahan permission write untuk jurnal. Dijalankan manual (Flyway disabled).

INSERT INTO core.permission (code, module, description)
SELECT 'fin.journal.write', 'fin', 'Buat/ubah jurnal manual'
WHERE NOT EXISTS (SELECT 1 FROM core.permission WHERE code = 'fin.journal.write');

-- Berikan permission jurnal write kepada ADMIN.
INSERT INTO core.role_permission (role_id, permission_id)
SELECT r.id, p.id
FROM core.role r
CROSS JOIN core.permission p
WHERE r.code = 'ADMIN'
  AND p.code = 'fin.journal.write'
  AND NOT EXISTS (
      SELECT 1 FROM core.role_permission rp
      WHERE rp.role_id = r.id AND rp.permission_id = p.id
  );

-- Backfill sys.user_permission dari seluruh permission peran yang melekat pada user.
-- Login UI menggabungkan kedua sumber ini, sehingga perubahan Role langsung berlaku.
INSERT INTO sys.user_permission (user_id, permission_code)
SELECT DISTINCT ur.user_id, p.code
FROM core.user_role ur
JOIN core.role_permission rp ON rp.role_id = ur.role_id
JOIN core.permission p ON p.id = rp.permission_id
WHERE NOT EXISTS (
    SELECT 1 FROM sys.user_permission up
    WHERE up.user_id = ur.user_id AND up.permission_code = p.code
);

-- Pastikan permission write tersedia juga untuk user ADMIN yang sudah ada.
INSERT INTO sys.user_permission (user_id, permission_code)
SELECT DISTINCT ur.user_id, 'fin.journal.write'
FROM core.user_role ur
JOIN core.role r ON r.id = ur.role_id
WHERE r.code = 'ADMIN'
  AND NOT EXISTS (
      SELECT 1 FROM sys.user_permission up
      WHERE up.user_id = ur.user_id AND up.permission_code = 'fin.journal.write'
  );
