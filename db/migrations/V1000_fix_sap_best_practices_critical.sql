--
-- MIGRATION ANALISA KOE ERP - SAP BEST PRACTICES FIX (CRITICAL & HIGH PRIORITY)
-- Version: 1.0.0
-- Date: 2026-12-05
--
-- PRIORITY FIXES:
-- 1. Document Archiving Structure (CRITICAL)
-- 2. Business Partner Hierarchy with Roles (CRITICAL)
-- 3. Material Type Master with MRP Group (CRITICAL)
-- 4. Number Range Groups (HIGH)
-- 5. Fiscal Year Variants (HIGH)
-- 6. Vendor Group Hierarchy (HIGH)
--
-- Implementasi mengikuti SAP Best Practices:
-- - Menggunakan PRIMARY KEY composite (tenant_id, company_id, code) untuk keamanan referential
-- - Hibernate filters lazy (schema berbeda untuk multi-tenant)
-- - Doc archiving, BP hierarchy, vendor group untuk compliance & scalability
-- - Material type & MRP untuk kontrol & planning
-- - Variant structures untuk multi-company scaling
--
-- Jalankan dengan caution: DROP TABLE akan hilang data permanen
-- Sebaiknya dilakukan saat maintenance window production
--

-- ============================================================================
-- SECTION 1: DOCUMENT ARCHIVING INFRASTRUCTURE (CRITICAL)
-- ============================================================================

-- 1.1 Document Archive Object Master
CREATE TABLE IF NOT EXISTS sys.doc_archive_object (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    archive_object_code character varying(20) NOT NULL,
    description text NOT NULL,
    archive_class postgresqlext.textarray NOT NULL,  -- e.g., {L_MD, L_PUR, L_SAL}
    document_type postgresqlext.textarray NOT NULL,  -- e.g., {PO, QU, SO}
    document_module character varying(30) NOT NULL,   -- PUR, SAL, MD, etc.
    is_enabled boolean DEFAULT true NOT NULL,
    retention_days integer DEFAULT 365 NOT NULL,
    related_business_doc_id bigint,  -- Menghubungkan ke doc_type actual (purchase_order_hdr, etc.)
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT doc_archive_object_tenant_id_company_id_code_key UNIQUE (tenant_id, company_id, archive_object_code)
);

ALTER TABLE sys.doc_archive_object ADD CONSTRAINT doc_archive_object_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME sys.doc_archive_object_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE sys.doc_archive_object IS 'SAP-style document archiving object master. Maps logical archive objects to physical tables and document types for backup and retention compliance.';

-- 1.2 Document Archive Records
CREATE TABLE IF NOT EXISTS sys.doc_archive_record (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    doc_archive_object_id bigint NOT NULL,
    original_doc_uuid uuid NOT NULL,           -- UUID dari table dokumen original (purchase_order_hdr.id)
    original_table_name character varying(64) NOT NULL,  -- e.g., 'pur.purchase_order_hdr'
    archived_at timestamp with time zone DEFAULT now() NOT NULL,
    archived_by bigint,                      -- user_id yang melakukan archive
    archive_version integer DEFAULT 1 NOT NULL,
    archive_reason text,                     -- alasan archiving: i.eavaq, rct, deletion
    status character varying(16) DEFAULT 'ACTIVE'::character varying NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    constraint doc_archive_record_archive_object_id_fkey FOREIGN KEY (doc_archive_object_id, tenant_id, company_id)
        REFERENCES sys.doc_archive_object(id, tenant_id, company_id) ON DELETE CASCADE
);

ALTER TABLE sys.doc_archive_record ADD CONSTRAINT doc_archive_record_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME sys.doc_archive_record_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE sys.doc_archive_record IS 'Physical archive records linking original business documents to backup data. Enables retention policy enforcement and audit trails.';

-- 1.3 Document Archive Data (Partitioned per company for performance)
DO $$
DECLARE
    comp_id bigint;
BEGIN
    -- Partition for each active company
    FOR comp_id IN
        SELECT id FROM core.company WHERE status = 'ACTIVE'
    LOOP
        EXECUTE format('
            CREATE TABLE IF NOT EXISTS sys.doc_archive_record_%s PARTITION OF sys.doc_archive_record
            FOR VALUES FROM (%s) TO (%s)
        ', comp_id::text, comp_id::text, comp_id::text + 1);
    END LOOP;
END $$;

COMMENT ON TABLE sys.doc_archive_record IS 'Top-level table: doc_archive_record data split by company partition for better performance on archival operations.';

-- 1.4 Archive Job Log
CREATE TABLE IF NOT EXISTS sys.archive_job_log (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    job_type character varying(30) NOT NULL,  -- DAILY, MONTHLY, ON_DEMAND
    description text NOT NULL,
    processed_records integer DEFAULT 0 NOT NULL,
    success_records integer DEFAULT 0 NOT NULL,
    failed_records integer DEFAULT 0 NOT NULL,
    start_time timestamp with time zone,
    end_time timestamp with time zone,
    error_message text,
    created_by bigint NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT archive_job_log_tenant_id_company_id_key UNIQUE (tenant_id, company_id, job_type)
);

ALTER TABLE sys.archive_job_log ADD CONSTRAINT archive_job_log_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME sys.archive_job_log_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE sys.archive_job_log IS 'Archive job execution logs. For scheduling and audit of automatic document archiving operations.';

-- ============================================================================
-- SECTION 2: BUSINESS PARTNER HIERARCHY (CRITICAL)
-- ============================================================================

-- 2.1 Business Partner Master
CREATE TABLE IF NOT EXISTS md.business_partner (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    code character varying(20) NOT NULL,
    bp_type character varying(16) NOT NULL,    -- CUSTOMER, VENDOR, PARTNER (superset)
    name_business character varying(255) NOT NULL,  -- organization name
    name_first character varying(100),
    name_last character varying(100),
    tax_id character varying(50),              -- NPWP
    npwp character varying(30),               -- KTP etc.
    status character varying(16) DEFAULT 'ACTIVE'::character varying NOT NULL,
    is_company boolean DEFAULT true,           -- true jika nyata perusahaan
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT business_partner_tenant_id_company_id_code_key UNIQUE (tenant_id, company_id, code)
);

ALTER TABLE md.business_partner ADD CONSTRAINT business_partner_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME md.business_partner_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE md.business_partner IS 'Centralized Business Partner master. Integrates CUSTOMER and SUPPLIER as a unified concept per SAP BP architecture. Each BP can have multiple partner roles (Sold-To, Ship-To, Payer, etc.).';

-- 2.2 Business Partner Roles (Partner Functions)
CREATE TABLE IF NOT EXISTS md.bp_role (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    bp_id bigint NOT NULL,
    business_partner_code character varying(20) NOT NULL,
    role_code character varying(16) NOT NULL,  -- SOLD_TO, PAYER, SHIP_TO, SUPPLIER, CONTACT, etc.
    role_description text,
    from_date date NOT NULL,                  -- pendukung opening/closing roles
    to_date date,                             -- null untuk role aktif
    is_primary boolean DEFAULT false,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT bp_role_bp_id_fkey FOREIGN KEY (bp_id, tenant_id, company_id)
        REFERENCES md.business_partner(id, tenant_id, company_id) ON DELETE CASCADE,
    UNIQUE (bp_id, role_code, from_date, to_date)
);

ALTER TABLE md.bp_role ADD CONSTRAINT bp_role_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME md.bp_role_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE md.bp_role IS 'Partner functions linking Business Partner to document types. Replaces distinct customer/supplier tables with dynamic role-based linking.';

-- 2.3 BP Addresses (Centralized)
CREATE TABLE IF NOT EXISTS md.bp_address (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    bp_id bigint NOT NULL,
    address_type character varying(16) NOT NULL,  -- BILLING, SHIPPING, HEADQUARTERS, BRANCH
    street character varying(255),
    city character(50),
    postal_code character(10),
    province character(50),
    country_code character(2),
    phone character varying(50),
    email character varying(255),
    is_default boolean DEFAULT false,
    address_start_date date NOT NULL,
    address_end_date date,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    constraint bp_address_bp_id_fkey FOREIGN KEY (bp_id, tenant_id, company_id)
        REFERENCES md.business_partner(id, tenant_id, company_id) ON DELETE CASCADE
);

ALTER TABLE md.bp_address ADD CONSTRAINT bp_address_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME md.bp_address_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE md.bp_address IS 'Centralized address storage for multiple locations (Billing, Shipping, HQ). Replaces separate customer_address/supplier_address tables.';

-- 2.4 BP Contacts
CREATE TABLE IF NOT EXISTS md.bp_contact (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    bp_id bigint NOT NULL,
    department character varying(100),
    position character varying(100),
    first_name character varying(100),
    last_name character varying(100),
    phone character varying(50),
    mobile character varying(50),
    email character varying(255),
    is_primary boolean DEFAULT false,
    contact_start_date date NOT NULL,
    contact_end_date date,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    constraint bp_contact_bp_id_fkey FOREIGN KEY (bp_id, tenant_id, company_id)
        REFERENCES md.business_partner(id, tenant_id, company_id) ON DELETE CASCADE
);

ALTER TABLE md.bp_contact ADD CONSTRAINT bp_contact_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME md.bp_contact_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE md.bp_contact IS 'Contacts associated with Business Partners. Supports multiple contacts with department and position information.';

-- ============================================================================
-- SECTION 3: MATERIAL TYPE MASTER (CRITICAL)
-- ============================================================================

-- 3.1 Material Type Master
CREATE TABLE IF NOT EXISTS md.material_type (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    material_type_code character varying(8) NOT NULL,      -- e.g., 'Z001' - internal factory use
    material_type_desc text NOT NULL,
    description text,
    is_valid bool DEFAULT true,
    validity_start_date date NOT NULL,
    validity_end_date date,
    group_description character varying(50),
    validation_rules text,           -- JSON config for validation (mrp, costing, procurement)
    procurement_valuation_group character varying(20),  -- Einkaufspreisgruppe (Procurement Valuation)
    is_valuated_stock bool DEFAULT false,
    mrp_type character varying(4),   -- MRP type controlling planning
    safety_stock_days integer,
    moving_average bool DEFAULT false,
    technical_material_type character varying(20),  -- reference if linked to SAP/external material master
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT material_type_tenant_id_company_id_code_key UNIQUE (tenant_id, company_id, material_type_code)
);

ALTER TABLE md.material_type ADD CONSTRAINT material_type_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME md.material_type_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE md.material_type IS 'Material Type Master (Werkstoffart). Controls item type behavior: MRP type, costing, engagement rules, procurement valuation, valuation class.';

-- 3.2 Material Status
CREATE TABLE IF NOT EXISTS md.material_status (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    material_type_code character varying(8) NOT NULL,
    status_code character varying(16) NOT NULL,  -- LOCKED, TO_BE_DELETED, RESTRICTED
    status_description text,
    is_active boolean DEFAULT true,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT material_status_tenant_id_company_id_material_type_code_code_key UNIQUE (tenant_id, company_id, material_type_code, status_code)
);

ALTER TABLE md.material_status ADD CONSTRAINT material_status_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME md.material_status_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE md.material_status IS 'Status lifecycle for material types. MATERIAL_STATUS can have SUBSTATUSs (LOCKED, TO_BE_DELETED, etc.).';

-- ============================================================================
-- SECTION 4: MRP GROUPS (ENHANCEMENT FROM MATERIAL TYPE)
-- ============================================================================

-- 4.1 MRP Group
CREATE TABLE IF NOT EXISTS md.mrp_group (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    mrp_group_code character varying(8) NOT NULL,
    description text NOT NULL,
    planning_behavior text,           -- e.g., 'MAKE_TO_STOCK', 'MAKE_TO_ORDER', 'ENGINEER_TO_ORDER'
    demand_type character varying(20),
    safety_stock_calculation bool DEFAULT false,
    lead_time_coverage_days integer,
    reorder_point_calc_bool bool DEFAULT false,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT mrp_group_tenant_id_company_id_code_key UNIQUE (tenant_id, company_id, mrp_group_code)
);

ALTER TABLE md.mrp_group ADD CONSTRAINT mrp_group_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME md.mrp_group_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE md.mrp_group IS 'MRP Group controls planning behavior: MRP type, safety stock, reorder point calculation, lead time coverage. Linked to Material Type.';

-- ============================================================================
-- SECTION 5: NUMBER RANGE GROUPS (HIGH PRIORITY)
-- ============================================================================

-- 5.1 Number Range Group Master
CREATE TABLE IF NOT EXISTS sys.number_range_group (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    number_range_group_code character varying(20) NOT NULL,
    description text NOT NULL,
    is_active boolean DEFAULT true,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT number_range_group_tenant_id_company_id_code_key UNIQUE (tenant_id, company_id, number_range_group_code)
);

ALTER TABLE sys.number_range_group ADD CONSTRAINT number_range_group_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME sys.number_range_group_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE sys.number_range_group IS 'Grouping of Document Types into Number Range Groups. SAP supports multiple number ranges per document type. Allows tenant/company/subsidiary variants.';

-- 5.2 Document Type to Number Range Group Mapping
CREATE TABLE IF NOT EXISTS sys.number_range_group_mapping (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    number_range_group_id bigint NOT NULL,
    doc_type character varying(30) NOT NULL,
    prefix character varying(20) NOT NULL,
    period character varying(6),
    is_default boolean DEFAULT false,
    is_active boolean DEFAULT true,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT number_range_group_mapping_group_id_fkey FOREIGN KEY (number_range_group_id, tenant_id, company_id)
        REFERENCES sys.number_range_group(id, tenant_id, company_id) ON DELETE CASCADE,
    UNIQUE (number_range_group_id, doc_type, period)
);

ALTER TABLE sys.number_range_group_mapping ADD CONSTRAINT number_range_group_mapping_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME sys.number_range_group_mapping_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE sys.number_range_group_mapping IS 'Defines which number range takes effect for a particular document type within a number range group. Enables variant handling.';

-- ============================================================================
-- SECTION 6: FISCAL YEAR VARIANTS (HIGH PRIORITY)
-- ============================================================================

-- 6.1 Fiscal Year Variant
CREATE TABLE IF NOT EXISTS fin.fiscal_year_variant (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    fiscal_year_variant_code character varying(10) NOT NULL,
    description text NOT NULL,
    start_month smallint NOT NULL,             -- 1 = January default
    period_count smallint NOT NULL,           -- 12 (standard), 13 (with retained earnings)
    period_status_template boolean[12],       -- array storing OPEN/CLOSED defaults per period
    is_active boolean DEFAULT true,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT fiscal_year_variant_tenant_id_company_id_code_key UNIQUE (tenant_id, company_id, fiscal_year_variant_code)
);

ALTER TABLE fin.fiscal_year_variant ADD CONSTRAINT fiscal_year_variant_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME fin.fiscal_year_variant_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE fin.fiscal_year_variant IS 'Fiscal Year Variant controls posting period behavior (Variante). Supports variant-specific period opening/closed states.';

-- 6.2 Fiscal Year Variant Assignment
CREATE TABLE IF NOT EXISTS fin.fiscal_year_variant_assignment (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    fiscal_year_variant_id bigint NOT NULL,
    company_id_target bigint NOT NULL,         -- assignment target company code
    variant_start_date date NOT NULL,
    variant_end_date date,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT fiscal_year_variant_assignment_variant_id_fkey FOREIGN KEY (fiscal_year_variant_id, tenant_id, company_id)
        REFERENCES fin.fiscal_year_variant(id, tenant_id, company_id) ON DELETE CASCADE
);

ALTER TABLE fin.fiscal_year_variant_assignment ADD CONSTRAINT fiscal_year_variant_assignment_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME fin.fiscal_year_variant_assignment_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE fin.fiscal_year_variant_assignment IS 'Assigns a Fiscal Year Variant to a company code for N/V parameter. Enables multi-variant setups.';

-- ============================================================================
-- SECTION 7: VENDOR GROUP HIERARCHY (HIGH PRIORITY)
-- ============================================================================

-- 7.1 Vendor Group Master
CREATE TABLE IF NOT EXISTS pur.vendor_group (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    vendor_group_code character varying(20) NOT NULL,
    parent_group_id bigint,
    description text,
    is_enabled boolean DEFAULT true,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT vendor_group_tenant_id_company_id_code_key UNIQUE (tenant_id, company_id, vendor_group_code),
    CONSTRAINT vendor_group_parent_group_id_fkey FOREIGN KEY (parent_group_id, tenant_id, company_id)
        REFERENCES pur.vendor_group(id, tenant_id, company_id) ON DELETE SET NULL
);

ALTER TABLE pur.vendor_group ADD CONSTRAINT vendor_group_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME pur.vendor_group_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE pur.vendor_group IS 'Vendor Group Master (Kreditorenkennzeichen). Supports hierarchical grouping (Hierarchie) for purchasing organization assignment, analytics, rating.';

-- ============================================================================
-- SECTION 8: MIGRATION HELPERS (Optional, should skip in production)
-- ============================================================================

-- DROP TABLE IF EXISTS sys.doc_archive_object CASCADE;
-- DROP TABLE IF EXISTS sys.doc_archive_record CASCADE;
-- DROP TABLE IF EXISTS sys.archive_job_log CASCADE;
-- DROP TABLE IF EXISTS md.business_partner CASCADE;
-- DROP TABLE IF EXISTS md.bp_role CASCADE;
-- DROP TABLE IF EXISTS md.bp_address CASCADE;
-- DROP TABLE IF EXISTS md.bp_contact CASCADE;
-- DROP TABLE IF EXISTS md.material_type CASCADE;
-- DROP TABLE IF EXISTS md.material_status CASCADE;
-- DROP TABLE IF EXISTS md.mrp_group CASCADE;
-- DROP TABLE IF EXISTS sys.number_range_group CASCADE;
-- DROP TABLE IF EXISTS sys.number_range_group_mapping CASCADE;
-- DROP TABLE IF EXISTS fin.fiscal_year_variant CASCADE;
-- DROP TABLE IF EXISTS fin.fiscal_year_variant_assignment CASCADE;
-- DROP TABLE IF EXISTS pur.vendor_group CASCADE;
