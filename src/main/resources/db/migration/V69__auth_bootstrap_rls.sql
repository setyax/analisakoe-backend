-- V69: Bootstrap autentikasi di bawah RLS.
--
-- Login/refresh belum punya tenant/company context, sehingga query biasa ke
-- core.app_user selalu diblokir RLS. Fungsi SECURITY DEFINER di bawah ini
-- hanya membaca tenant/company untuk username/user id yang diminta; password
-- hash dan data sensitif lain tidak pernah dikembalikan.
--
-- Jalankan manual via psql (spring.flyway.enabled=false):
--   psql -U postgres -d analisakoe -f V69__auth_bootstrap_rls.sql

CREATE OR REPLACE FUNCTION core.auth_find_user(p_username text)
RETURNS TABLE (user_id bigint, tenant_id bigint, default_company_id bigint)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = core, pg_temp
AS $$
    SELECT u.id,
           u.tenant_id,
           COALESCE(
               u.default_company_id,
               (SELECT uc.company_id
                  FROM core.user_company uc
                 WHERE uc.user_id = u.id
                 ORDER BY uc.company_id
                 LIMIT 1)
           )
      FROM core.app_user u
     WHERE u.username = p_username
     LIMIT 1
$$;

CREATE OR REPLACE FUNCTION core.auth_find_user_by_id(p_user_id bigint)
RETURNS TABLE (user_id bigint, tenant_id bigint, default_company_id bigint)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = core, pg_temp
AS $$
    SELECT u.id,
           u.tenant_id,
           COALESCE(
               u.default_company_id,
               (SELECT uc.company_id
                  FROM core.user_company uc
                 WHERE uc.user_id = u.id
                 ORDER BY uc.company_id
                 LIMIT 1)
           )
      FROM core.app_user u
     WHERE u.id = p_user_id
     LIMIT 1
$$;

REVOKE ALL ON FUNCTION core.auth_find_user(text) FROM PUBLIC;
REVOKE ALL ON FUNCTION core.auth_find_user_by_id(bigint) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION core.auth_find_user(text) TO analisakoe_app;
GRANT EXECUTE ON FUNCTION core.auth_find_user_by_id(bigint) TO analisakoe_app;

-- Policy RLS: setelah RESET, current_setting(..., true) berisi string kosong,
-- bukan NULL. NULLIF mencegah cast ''::bigint gagal dan membuat policy
-- mengembalikan false (tidak ada baris) saat context tidak tersedia.
DO $$
DECLARE
    r RECORD;
    has_tenant BOOLEAN;
    has_company BOOLEAN;
BEGIN
    FOR r IN
        SELECT table_schema, table_name
        FROM information_schema.tables
        WHERE table_schema IN ('core', 'md', 'pur', 'sal', 'inv', 'fin', 'hr', 'sys')
          AND table_type = 'BASE TABLE'
    LOOP
        SELECT EXISTS (
            SELECT 1 FROM information_schema.columns
            WHERE table_schema = r.table_schema
              AND table_name = r.table_name
              AND column_name = 'tenant_id'
        ) INTO has_tenant;

        IF NOT has_tenant THEN
            CONTINUE;
        END IF;

        SELECT EXISTS (
            SELECT 1 FROM information_schema.columns
            WHERE table_schema = r.table_schema
              AND table_name = r.table_name
              AND column_name = 'company_id'
        ) INTO has_company;

        IF has_company THEN
            EXECUTE format(
                'ALTER POLICY %I ON %I.%I USING (tenant_id = NULLIF(current_setting(''app.tenant_id'', true), '''')::bigint AND company_id = NULLIF(current_setting(''app.company_id'', true), '''')::bigint) WITH CHECK (tenant_id = NULLIF(current_setting(''app.tenant_id'', true), '''')::bigint AND company_id = NULLIF(current_setting(''app.company_id'', true), '''')::bigint);',
                r.table_name || '_rls', r.table_schema, r.table_name
            );
        ELSE
            EXECUTE format(
                'ALTER POLICY %I ON %I.%I USING (tenant_id = NULLIF(current_setting(''app.tenant_id'', true), '''')::bigint) WITH CHECK (tenant_id = NULLIF(current_setting(''app.tenant_id'', true), '''')::bigint);',
                r.table_name || '_rls', r.table_schema, r.table_name
            );
        END IF;
    END LOOP;
END $$;
