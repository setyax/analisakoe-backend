-- ============================================================================
-- V84 : Grup Menu "Reports & Analytics" + Permission Executive Analytics
-- ----------------------------------------------------------------------------
-- Menghimpun seluruh laporan keuangan, stok, HPP, aging, dan audit anomali
-- ke dalam satu folder navigasi SAP-style "Reports & Analytics".
--
-- Catatan:
--  * Sidebar utama dirender statis dari templates/fragments/sidebar.html.
--    Migrasi ini menjaga agar core.menu (menu tree server-side) konsisten.
--  * Idempoten: aman dijalankan ulang (ON CONFLICT + ON CONFLICT DO UPDATE).
--  * Read-only reporting: GRANT SELECT untuk role aplikasi.
-- ============================================================================

-- 1) Permission level halaman Executive Analytics -----------------------------
INSERT INTO core.permission (code, module, description)
VALUES ('report.exec.read', 'fin', 'Lihat Executive Analytics (KPI Read-only)')
ON CONFLICT (code) DO NOTHING;

-- 2) Berikan permission ke ADMIN dan role yang sudah memegang laporan finance
INSERT INTO core.role_permission (role_id, permission_id)
SELECT r.id, p.id
FROM core.role r
CROSS JOIN core.permission p
WHERE p.code = 'report.exec.read'
  AND (
        r.code = 'ADMIN'
        OR EXISTS (
            SELECT 1
            FROM core.role_permission rp
            JOIN core.permission p2 ON p2.id = rp.permission_id
            WHERE rp.role_id = r.id
              AND p2.code IN ('fin.report.is', 'fin.report.bs', 'fin.journal.read')
        )
      )
ON CONFLICT (role_id, permission_id) DO NOTHING;

-- 3) Backfill sys.user_permission supaya sesi UI langsung mengenali permission
INSERT INTO sys.user_permission (user_id, permission_code)
SELECT DISTINCT ur.user_id, 'report.exec.read'
FROM core.user_role ur
JOIN core.role_permission rp ON rp.role_id = ur.role_id
JOIN core.permission p ON p.id = rp.permission_id
WHERE p.code = 'report.exec.read'
ON CONFLICT (user_id, permission_code) DO NOTHING;

-- 4) Folder induk "Reports & Analytics" --------------------------------------
INSERT INTO core.menu (parent_id, code, name, path, icon, sort_order, is_header, required_permission, status)
VALUES (NULL, 'reports', 'Reports & Analytics', NULL, 'chart-bar', 55, TRUE, 'report.exec.read', 'ACTIVE')
ON CONFLICT (code) DO UPDATE
SET name                = EXCLUDED.name,
    icon                = EXCLUDED.icon,
    sort_order          = EXCLUDED.sort_order,
    is_header           = TRUE,
    required_permission = EXCLUDED.required_permission,
    status              = 'ACTIVE',
    updated_at          = NOW();

-- 5) Anak-anak menu: Executive Analytics + tautan pintas laporan yang ada -----
--    fin.report.is / fin.report.bs di-reparent dari folder Finance ke sini
--    sekaligus path-nya diperbaiki ke endpoint yang benar (fin-reports/*).
INSERT INTO core.menu (parent_id, code, name, path, icon, sort_order, is_header, required_permission, status)
SELECT p.id, v.code, v.name, v.path, v.icon, v.sort_order, FALSE, v.perm, 'ACTIVE'
FROM core.menu p
CROSS JOIN (VALUES
    ('reports.exec',           'Executive Analytics (KPI)', '/ui/reports/executive-analytics',    'tachometer-alt',      10, 'report.exec.read'),
    ('fin.report.is',          'Income Statement',          '/ui/finance/fin-reports/income-statement', 'chart-line',     20, 'fin.report.is'),
    ('fin.report.bs',          'Balance Sheet',             '/ui/finance/fin-reports/balance-sheet',    'balance-scale',  30, 'fin.report.bs'),
    ('reports.tb',             'Trial Balance',             '/ui/finance/fin-reports/trial-balance',    'list-ol',        40, NULL),
    ('reports.cf',             'Cash Flow',                 '/ui/finance/fin-reports/cash-flow',        'water',          50, NULL),
    ('reports.aging.ar',       'AR Aging',                  '/ui/finance/reports/aging',                'hourglass-half', 60, NULL),
    ('reports.aging.ap',       'AP Aging',                  '/ui/finance/reports/ap-aging',             'hourglass-end',  70, NULL),
    ('reports.cogs',           'COGS & Margin',             '/ui/inventory/cogs',                       'cubes',          80, NULL),
    ('reports.inv.movement',   'Inventory Report',          '/ui/inventory/reports/movement',           'chart-bar',      90, NULL),
    ('reports.inv.balance',    'Stock Balance',             '/ui/inventory/stock-balance',              'boxes',         100, NULL),
    ('reports.anomaly',        'Anomaly Audit',             '/ui/finance/anomalies',                    'shield-alt',    110, NULL),
    ('reports.consolidation',  'Consolidated Report',       '/ui/finance/consolidation',                'globe',         120, NULL)
) AS v(code, name, path, icon, sort_order, perm)
WHERE p.code = 'reports'
ON CONFLICT (code) DO UPDATE
SET parent_id           = EXCLUDED.parent_id,
    name                = EXCLUDED.name,
    path                = EXCLUDED.path,
    icon                = EXCLUDED.icon,
    sort_order          = EXCLUDED.sort_order,
    is_header           = FALSE,
    required_permission = EXCLUDED.required_permission,
    status              = 'ACTIVE',
    updated_at          = NOW();

-- 6) Pastikan tidak ada anak yatim bila folder induk pernah dibuat manual -----
UPDATE core.menu
SET parent_id  = (SELECT id FROM core.menu WHERE code = 'reports'),
    updated_at = NOW()
WHERE code IN ('reports.exec', 'fin.report.is', 'fin.report.bs', 'reports.tb', 'reports.cf',
               'reports.aging.ar', 'reports.aging.ap', 'reports.cogs', 'reports.inv.movement',
               'reports.inv.balance', 'reports.anomaly', 'reports.consolidation');

-- 7) GRANT read-only ke role aplikasi (analitik tidak menulis data) -----------
GRANT SELECT ON ALL TABLES IN SCHEMA core TO analisakoe_app;
GRANT SELECT ON ALL TABLES IN SCHEMA sys  TO analisakoe_app;
GRANT SELECT ON ALL TABLES IN SCHEMA fin  TO analisakoe_app;
GRANT SELECT ON ALL TABLES IN SCHEMA sal  TO analisakoe_app;
GRANT SELECT ON ALL TABLES IN SCHEMA pur  TO analisakoe_app;
GRANT SELECT ON ALL TABLES IN SCHEMA inv  TO analisakoe_app;
GRANT SELECT ON ALL TABLES IN SCHEMA md   TO analisakoe_app;
