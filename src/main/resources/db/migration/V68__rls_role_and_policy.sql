-- V68: Role aplikasi + RLS policy untuk semua tabel tenant/company.
-- Jalankan manual via psql sebelum switch user app. Password role tidak disimpan di repo:
--   psql -v app_role_password='<password-kuat>' -f V68__rls_role_and_policy.sql
-- Tanpa -v app_role_password, ALTER ROLE di bawah akan gagal (disengaja).

-- 1. Role aplikasi
DO $$
BEGIN
    IF NOT EXISTS (SELECT FROM pg_catalog.pg_roles WHERE rolname = 'analisakoe_app') THEN
        CREATE ROLE analisakoe_app LOGIN;
    END IF;
END
$$;

ALTER ROLE analisakoe_app WITH LOGIN PASSWORD :'app_role_password';

GRANT CONNECT ON DATABASE analisakoe TO analisakoe_app;
GRANT USAGE ON SCHEMA core, md, pur, sal, inv, fin, hr, sys TO analisakoe_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA core, md, pur, sal, inv, fin, hr, sys TO analisakoe_app;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA core, md, pur, sal, inv, fin, hr, sys TO analisakoe_app;

-- 2. Enable RLS + Policy otomatis untuk semua tabel yang punya tenant_id
DO $$
DECLARE
    r RECORD;
    has_tenant BOOLEAN;
    has_company BOOLEAN;
    policy_sql TEXT;
BEGIN
    FOR r IN
        SELECT table_schema, table_name
        FROM information_schema.tables
        WHERE table_schema IN ('core', 'md', 'pur', 'sal', 'inv', 'fin', 'hr', 'sys')
          AND table_type = 'BASE TABLE'
    LOOP
        SELECT EXISTS (
            SELECT 1 FROM information_schema.columns
            WHERE table_schema = r.table_schema AND table_name = r.table_name AND column_name = 'tenant_id'
        ) INTO has_tenant;

        SELECT EXISTS (
            SELECT 1 FROM information_schema.columns
            WHERE table_schema = r.table_schema AND table_name = r.table_name AND column_name = 'company_id'
        ) INTO has_company;

        IF has_tenant THEN
            EXECUTE format('ALTER TABLE %I.%I ENABLE ROW LEVEL SECURITY;', r.table_schema, r.table_name);
            EXECUTE format('ALTER TABLE %I.%I FORCE ROW LEVEL SECURITY;', r.table_schema, r.table_name);
            EXECUTE format('DROP POLICY IF EXISTS %I ON %I.%I;', r.table_name || '_rls', r.table_schema, r.table_name);

            IF has_company THEN
                policy_sql := format(
                    'CREATE POLICY %I ON %I.%I USING (tenant_id = NULLIF(current_setting(''app.tenant_id'', true), '''')::bigint AND company_id = NULLIF(current_setting(''app.company_id'', true), '''')::bigint) WITH CHECK (tenant_id = NULLIF(current_setting(''app.tenant_id'', true), '''')::bigint AND company_id = NULLIF(current_setting(''app.company_id'', true), '''')::bigint);',
                    r.table_name || '_rls', r.table_schema, r.table_name
                );
            ELSE
                policy_sql := format(
                    'CREATE POLICY %I ON %I.%I USING (tenant_id = NULLIF(current_setting(''app.tenant_id'', true), '''')::bigint) WITH CHECK (tenant_id = NULLIF(current_setting(''app.tenant_id'', true), '''')::bigint);',
                    r.table_name || '_rls', r.table_schema, r.table_name
                );
            END IF;
            EXECUTE policy_sql;
        END IF;
    END LOOP;
END $$;
