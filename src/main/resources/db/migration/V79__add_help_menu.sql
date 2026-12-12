-- V79: Grup menu "Help & Panduan" — Alur Proses & Roadmap, Panduan Anomali.
-- Catatan: nama V77__add_help_menu.sql yang diminta sudah terpakai
-- (V77__create_anomaly_resolution.sql), maka dipakai V79.
-- Kedua halaman dapat diakses semua user yang login (required_permission NULL).
--
-- Jalankan manual via psql sebagai superuser (Flyway disabled):
--   psql -U postgres -d analisakoe -f V79__add_help_menu.sql

-- Grup header Help & Panduan (root menu, tanpa permission)
INSERT INTO core.menu (parent_id, code, name, path, icon, sort_order, is_header, required_permission)
SELECT NULL, 'help', 'Help & Panduan', NULL, 'circle-question', 90, TRUE, NULL
WHERE NOT EXISTS (SELECT 1 FROM core.menu WHERE code = 'help');

-- Sub-menu
INSERT INTO core.menu (parent_id, code, name, path, icon, sort_order, is_header, required_permission)
SELECT (SELECT id FROM core.menu WHERE code = 'help'),
       m.code, m.name, m.path, m.icon, m.sort, FALSE, NULL
FROM (VALUES
    ('help.processflow', 'Alur Proses & Roadmap', '/ui/help/process-flow', 'route', 91),
    ('help.anomalyguide', 'Panduan Anomali',       '/ui/help/anomaly-guide', 'book-open', 92)
) AS m(code, name, path, icon, sort)
WHERE NOT EXISTS (SELECT 1 FROM core.menu c WHERE c.code = m.code);
