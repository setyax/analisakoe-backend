-- Penomoran dokumen harus unik per tenant + company + doc type + periode.
-- Dijalankan manual karena Flyway dinonaktifkan (app.context.strict=true, flyway.enabled=false).

ALTER TABLE core.number_range ADD COLUMN IF NOT EXISTS company_id BIGINT;

-- Baris lama dibuat saat hanya ada company default 11.
UPDATE core.number_range SET company_id = 11 WHERE company_id IS NULL;

ALTER TABLE core.number_range ALTER COLUMN company_id SET NOT NULL;

ALTER TABLE core.number_range
    DROP CONSTRAINT IF EXISTS number_range_tenant_id_doc_type_period_key;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conname = 'number_range_tenant_company_doc_type_period_key'
    ) THEN
        ALTER TABLE core.number_range
            ADD CONSTRAINT number_range_tenant_company_doc_type_period_key
            UNIQUE (tenant_id, company_id, doc_type, period);
    END IF;
END $$;
