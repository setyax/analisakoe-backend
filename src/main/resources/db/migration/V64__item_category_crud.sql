-- V64: dukungan CRUD Item Category (tabel md.item_category sudah ada di schema.sql).
-- Flyway dinonaktifkan; jalankan SQL ini manual/idempoten via psql.

CREATE INDEX IF NOT EXISTS idx_item_category_tenant_parent
    ON md.item_category (tenant_id, parent_id);

CREATE INDEX IF NOT EXISTS idx_item_category_tenant_name
    ON md.item_category (tenant_id, name);

INSERT INTO core.menu (parent_id, code, name, path, icon, sort_order, is_header, required_permission)
SELECT p.id, 'md.item_categories', 'Item Categories', '/ui/master/item-categories',
       'tags', 26.5, FALSE, 'md.item.read'
FROM core.menu p
WHERE p.code = 'masterdata'
ON CONFLICT (code) DO NOTHING;
