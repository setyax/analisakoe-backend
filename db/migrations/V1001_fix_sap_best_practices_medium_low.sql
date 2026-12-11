--
-- MIGRATION ANALISA KOE ERP - SAP BEST PRACTICES FIX (MEDIUM & LOW PRIORITY)
-- Version: 1.0.0
-- Date: 2026-12-05
--
-- PRIORITY FIXES:
-- 1. Business Area (MEDIUM)
-- 2. Functional Area (MEDIUM)
-- 3. Internal Orders (MEDIUM)
-- 4. Statistical Key Figures (MEDIUM)
-- 5. Batch Classification with Characteristics (MEDIUM)
-- 6. Vendor Rating System (MEDIUM)
-- 7. Purchase Info Records with Last Price Date (MEDIUM)
-- 8. Material Safety Data / SDS (MEDIUM)
-- 9. Doc Texts - Header/Line/Long Texts (MEDIUM)
-- 10. Cost Element Hierarchy (MEDIUM)
-- 11. Company Code Multi-Currency (MEDIUM)
-- 12. Statistical Key Figures for CO-PA (MEDIUM)
-- 13. Asset Category / Insurance (MEDIUM)
-- 14. Vendor Consignment Stock (MEDIUM)
-- 15. Extended Document Texts (LOW)
-- 16. Foreign Trade / Partner Functions (LOW)
--
--
-- Jalankan dengan caution: DROP TABLE akan hilang data permanen
-- Sebaiknya dilakukan saat maintenance window production
--

-- ============================================================================
-- SECTION 1: BUSINESS AREA (MEDIUM PRIORITY)
-- ============================================================================

-- 1.1 Business Area Master
CREATE TABLE IF NOT EXISTS fin.business_area (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    business_area_code character varying(20) NOT NULL,
    description text NOT NULL,
    is_active boolean DEFAULT true NOT NULL,
    parent_business_area_id bigint,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT business_area_tenant_id_company_id_code_key UNIQUE (tenant_id, company_id, business_area_code),
    CONSTRAINT business_area_parent_business_area_id_fkey FOREIGN KEY (parent_business_area_id, tenant_id, company_id)
        REFERENCES fin.business_area(id, tenant_id, company_id) ON DELETE SET NULL
);

ALTER TABLE fin.business_area ADD CONSTRAINT business_area_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME fin.business_area_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE fin.business_area IS 'Business Area Master (Geschäftsbereich). Component of Operating Concern for internal reporting and analysis.';

-- 1.2 Business Area Assignment (to company for external reporting)
CREATE TABLE IF NOT EXISTS fin.business_area_assignment (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    business_area_id bigint NOT NULL,
    year integer NOT NULL,
    is_active boolean DEFAULT true NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT business_area_assignment_tenant_id_company_id_target_key UNIQUE (tenant_id, company_id, id),
    CONSTRAINT business_area_assignment_business_area_id_fkey FOREIGN KEY (business_area_id, tenant_id, company_id)
        REFERENCES fin.business_area(id, tenant_id, company_id) ON DELETE CASCADE
);

ALTER TABLE fin.business_area_assignment ADD CONSTRAINT business_area_assignment_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME fin.business_area_assignment_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE fin.business_area_assignment IS 'Assignment of Business Area to Company for group reporting.';

-- ============================================================================
-- SECTION 2: FUNCTIONAL AREA (MEDIUM PRIORITY)
-- ============================================================================

-- 2.1 Functional Area Master
CREATE TABLE IF NOT EXISTS fin.functional_area (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    functional_area_code character varying(20) NOT NULL,
    description text NOT NULL,
    is_active boolean DEFAULT true NOT NULL,
    parent_functional_area_id bigint,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT functional_area_tenant_id_company_id_code_key UNIQUE (tenant_id, company_id, functional_area_code),
    CONSTRAINT functional_area_parent_functional_area_id_fkey FOREIGN KEY (parent_functional_area_id, tenant_id, company_id)
        REFERENCES fin.functional_area(id, tenant_id, company_id) ON DELETE SET NULL
);

ALTER TABLE fin.functional_area ADD CONSTRAINT functional_area_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME fin.functional_area_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE fin.functional_area IS 'Functional Area Master (Funktionellen Bereich). Component of Operating Concern for internal reporting.';

-- ============================================================================
-- SECTION 3: INTERNAL ORDERS (MEDIUM PRIORITY)
-- ============================================================================

-- 3.1 Internal Orders Master
CREATE TABLE IF NOT EXISTS fin.internal_order (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    order_number character varying(30) NOT NULL,
    description text NOT NULL,
    order_type character varying(10) NOT NULL,  -- INTERNAL, TRNb (Trukbenzina), TRNt (Truktanker)
    order_group character varying(10),          -- organizer
    is_active boolean DEFAULT true NOT NULL,
    order_start_date date,
    order_end_date date,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT internal_order_tenant_id_company_id_order_number_key UNIQUE (tenant_id, company_id, order_number)
);

ALTER TABLE fin.internal_order ADD CONSTRAINT internal_order_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME fin.internal_order_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE fin.internal_order IS 'Internal Orders (Interne Aufträge) for temporary cost objects for controlling.';

-- ============================================================================
-- SECTION 4: STATISTICAL KEY FIGURES (MEDIUM PRIORITY)
-- ============================================================================

-- 4.1 Statistical Key Figures Master
CREATE TABLE IF NOT EXISTS fin.statistical_key_figure (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    key_figure_code character varying(20) NOT NULL,
    description text NOT NULL,
    is_active boolean DEFAULT true NOT NULL,
    is_posting_allowed boolean DEFAULT false NOT NULL,
    is_net_value_based boolean DEFAULT false NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT statistical_key_figure_tenant_id_company_id_code_key UNIQUE (tenant_id, company_id, key_figure_code)
);

ALTER TABLE fin.statistical_key_figure ADD CONSTRAINT statistical_key_figure_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME fin.statistical_key_figure_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE fin.statistical_key_figure IS 'Statistical Key Figure Master (Zahlenwertmerker). Identifiers to be entered in accounting FI for internal and external analysis.';

-- 4.2 Statistical Key Figure Assignment to CO-PA (CO-PA LVS)
CREATE TABLE IF NOT EXISTS fin.statistical_key_figure_assignment (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    key_figure_code character varying(20) NOT NULL,
    statistic_attribute character varying(30) NOT NULL,  -- COST_CENTER, PROFIT_CENTER, etc.
    is_active boolean DEFAULT true NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT statistical_key_figure_assignment_tenant_id_company_id_key_code_statistic_key UNIQUE (tenant_id, company_id, key_figure_code, statistic_attribute)
);

ALTER TABLE fin.statistical_key_figure_assignment ADD CONSTRAINT statistical_key_figure_assignment_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME fin.statistical_key_figure_assignment_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE fin.statistical_key_figure_assignment IS 'Assignment of Statistical Key Figures to CO-PA LVS (Profitability Analysis).';

-- ============================================================================
-- SECTION 5: BATCH CLASSIFICATION - CHARACTERISTICS (MEDIUM PRIORITY)
-- ============================================================================

-- 5.1 Batch Characteristic Global (Katalog Eigenschaften)
CREATE TABLE IF NOT EXISTS md.batch_characteristic_global (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    characteristic_code character varying(20) NOT NULL,
    description text NOT NULL,
    characteristic_type character varying(20) NOT NULL,  -- STRING, NUMERIC, DATE, ENUM
    is_active boolean DEFAULT true NOT NULL,
    is_mandatory boolean DEFAULT false NOT NULL,
    quantization type: character varying(20),
    quantization unit: character varying(20),
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT batch_characteristic_global_tenant_id_company_id_code_key UNIQUE (tenant_id, company_id, characteristic_code)
);

ALTER TABLE md.batch_characteristic_global ADD CONSTRAINT batch_characteristic_global_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME md.batch_characteristic_global_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE md.batch_characteristic_global IS 'Batch Characteristic Global (Eigenschaftsdefinition). Predefined characteristics for batch classification globally.';

-- 5.2 Batch Characteristic Values
CREATE TABLE IF NOT EXISTS md.batch_characteristic_value (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    characteristic_id bigint NOT NULL,
    value_code character varying(50) NOT NULL,
    value_description text,
    is_active boolean DEFAULT true NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT batch_characteristic_value_tenant_id_company_id_key_code UNIQUE (tenant_id, company_id, characteristic_id, value_code),
    CONSTRAINT batch_characteristic_value_characteristic_id_fkey FOREIGN KEY (characteristic_id, tenant_id, company_id)
        REFERENCES md.batch_characteristic_global(id, tenant_id, company_id) ON DELETE CASCADE
);

ALTER TABLE md.batch_characteristic_value ADD CONSTRAINT batch_characteristic_value_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME md.batch_characteristic_value_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE md.batch_characteristic_value IS 'Batch Characteristic Values (Eigenschaftswerte). Enum values for batch characteristics.';

-- 5.3 Batch Classification Assignment (Katalog Merkmalswerte)
CREATE TABLE IF NOT EXISTS md.item_batch_classification (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    item_id bigint NOT NULL,
    batch_id bigint NOT NULL,
    characteristic_id bigint NOT NULL,
    characteristic_value_id bigint NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT item_batch_classification_tenant_id_company_id_key_unique UNIQUE (tenant_id, company_id, item_id, batch_id, characteristic_id),
    CONSTRAINT item_batch_classification_item_id_fkey FOREIGN KEY (item_id, tenant_id, company_id)
        REFERENCES md.item(id, tenant_id, company_id) ON DELETE CASCADE,
    CONSTRAINT item_batch_classification_batch_id_fkey FOREIGN KEY (batch_id, tenant_id, company_id)
        REFERENCES md.item_batch(id, tenant_id, company_id) ON DELETE CASCADE,
    CONSTRAINT item_batch_classification_characteristic_id_fkey FOREIGN KEY (characteristic_id, tenant_id, company_id)
        REFERENCES md.batch_characteristic_global(id, tenant_id, company_id) ON DELETE RESTRICT,
    CONSTRAINT item_batch_classification_value_id_fkey FOREIGN KEY (characteristic_value_id, tenant_id, company_id)
        REFERENCES md.batch_characteristic_value(id, tenant_id, company_id) ON DELETE RESTRICT
);

ALTER TABLE md.item_batch_classification ADD CONSTRAINT item_batch_classification_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME md.item_batch_classification_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE md.item_batch_classification IS 'Batch Data (Chargenverwaltung) - Batch Classification. Links item batch to characteristic values.';

-- ============================================================================
-- SECTION 6: VENDOR RATING SYSTEM (MEDIUM PRIORITY)
-- ============================================================================

-- 6.1 Vendor Rating Category
CREATE TABLE IF NOT EXISTS pur.vendor_rating_category (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    category_code character varying(20) NOT NULL,
    category_name text NOT NULL,
    is_active boolean DEFAULT true NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT vendor_rating_category_tenant_id_company_id_code_key UNIQUE (tenant_id, company_id, category_code)
);

ALTER TABLE pur.vendor_rating_category ADD CONSTRAINT vendor_rating_category_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME pur.vendor_rating_category_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE pur.vendor_rating_category IS 'Vendor Rating Categories (Kundenbewertungsgruppe). Types of vendor ratings: delivery, quality, price.';

-- 6.2 Vendor Rating Score
CREATE TABLE IF NOT EXISTS pur.vendor_rating (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    vendor_id bigint NOT NULL,
    category_id bigint NOT NULL,
    score_numeric numeric(5,2) NOT NULL,  -- 0-100
    score_description text,               -- 'Excellent', 'Good', 'Fair', 'Poor'
    rating_date date NOT NULL,
    comment text,
    evaluated_by bigint NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT vendor_rating_vendor_id_category_id_date_key UNIQUE (tenant_id, company_id, vendor_id, category_id, rating_date)
);

ALTER TABLE pur.vendor_rating ADD CONSTRAINT vendor_rating_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME pur.vendor_rating_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE pur.vendor_rating IS 'Vendor Rating Records (Kundenbewertung). Tracks performance scores by category (delivery, quality, price) over time.';

-- 6.3 Vendor Rating Summary (Averages)
CREATE TABLE IF NOT EXISTS pur.vendor_rating_summary (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    vendor_id bigint NOT NULL,
    rating_date date NOT NULL,
    avg_score numeric(5,2),
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    UNIQUE (tenant_id, company_id, vendor_id, rating_date)
);

ALTER TABLE pur.vendor_rating_summary ADD CONSTRAINT vendor_rating_summary_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME pur.vendor_rating_summary_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE pur.vendor_rating_summary IS 'Vendor Rating Summary - Average scores per date for quick analysis.';

-- ============================================================================
-- SECTION 7: PURCHASE INFO RECORDS (MEDIUM PRIORITY)
-- ============================================================================

-- 7.1 Purchase Information Record (Material-Supplier Relationship)
CREATE TABLE IF NOT EXISTS pur.purchase_info_record (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    material_id bigint NOT NULL,
    supplier_id bigint NOT NULL,
    info_record_type character varying(16) DEFAULT 'STANDARD'::character varying NOT NULL,
    item_price_group numeric(18,4),           -- Procurement valuation group
    material_group character varying(20),
    supplier_info_record_id bigint,           -- If replicated from external SAP
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT purchase_info_record_material_id_supplier_id_key UNIQUE (tenant_id, company_id, material_id, supplier_id),
    CONSTRAINT purchase_info_record_material_id_fkey FOREIGN KEY (material_id, tenant_id, company_id)
        REFERENCES md.item(id, tenant_id, company_id) ON DELETE CASCADE,
    CONSTRAINT purchase_info_record_supplier_id_fkey FOREIGN KEY (supplier_id, tenant_id, company_id)
        REFERENCES md.supplier(id, tenant_id, company_id) ON DELETE CASCADE
);

ALTER TABLE pur.purchase_info_record ADD CONSTRAINT purchase_info_record_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME pur.purchase_info_record_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE pur.purchase_info_record IS 'Vendor Document Info Record (Lieferantenbeziehungen auf Artikel). Master relationship between material and supplier with quantity structures.';

-- ============================================================================
-- SECTION 8: MATERIAL SAFETY DATA / SDS (MEDIUM PRIORITY)
-- ============================================================================

-- 8.1 Material Safety Data Sheet (SDS / MSDS)
CREATE TABLE IF NOT EXISTS md.material_safety_data (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    material_id bigint NOT NULL,
    document_number character varying(20) NOT NULL,
    document_type character varying(20) NOT NULL,  -- SDS, MSDS, REACH, etc.
    issuing_country_code character(10),
    validity_start_date date NOT NULL,
    validity_end_date date,
    relevance_date date,
    link_url text,
    standard_version character varying(20),
    is_active boolean DEFAULT true NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    UNIQUE (tenant_id, company_id, material_id, document_number, document_type)
);

ALTER TABLE md.material_safety_data ADD CONSTRAINT material_safety_data_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME md.material_safety_data_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE md.material_safety_data IS 'Material Safety Data Sheet (Materialgesundheits- und Schadstoffinformation) - GHS compliance records.';

-- ============================================================================
-- SECTION 9: DOC TEXTS - STRUCTURES (MEDIUM PRIORITY)
-- ============================================================================

-- 9.1 Document Text ID Tables (per module) - Material Master examples
CREATE TABLE IF NOT EXISTS md.item_text (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    item_id bigint NOT NULL,
    text_id character varying(10) NOT NULL,  -- SHORT, LONG, HIERARCHY
    language character(3) NOT NULL,         -- ID, EN, etc.
    text text NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT item_text_tenant_id_company_id_item_id_text_id_key UNIQUE (tenant_id, company_id, item_id, text_id, language)
);

ALTER TABLE md.item_text ADD CONSTRAINT item_text_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME md.item_text_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE md.item_text IS 'Document Texts per item (Materialstexte). Supports short description (SHORT), long description (LONG), hierarchy (HIERARCHY).';

-- 9.2 Document Text Tables purchase and sales modules
-- Create generic text table for modular extension
CREATE TABLE IF NOT EXISTS sys.doc_text (
    text_id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    text_type character varying(20) NOT NULL,  -- PO, PR, SO, INVOICE, etc.
    entity_id bigint NOT NULL,
    text_id_type character varying(10) NOT NULL,  -- HEADER, LINE_ITEM, etc.
    text_category character varying(20),     -- SHORT, LONG, HEADER, LINE_ITEM
    language character(3) NOT NULL,
    text text NOT NULL,
    is_system text boolean DEFAULT false,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL
);

ALTER TABLE sys.doc_text ADD CONSTRAINT doc_text_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME sys.doc_text_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE sys.doc_text IS 'Generic Document Text Storage. Supports multi-level texts (short, long, header, line item) per document module.';

-- ============================================================================
-- SECTION 10: COST ELEMENT HIERARCHY (MEDIUM PRIORITY)
-- ============================================================================

-- 10.1 Cost Element Hierarchy
CREATE TABLE IF NOT EXISTS fin.cost_element_hierarchy (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    parent_id bigint,
    cost_element_id bigint NOT NULL,
    cost_element_code character varying(20) NOT NULL,
    cost_element_name character varying(200) NOT NULL,
    cost_element_type character varying(20) DEFAULT 'MANUAL'::character varying NOT NULL,  -- PRIMARY/SECONDARY/MATERIAL/LABOR/FACOS
    is_active boolean DEFAULT true NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT cost_element_hierarchy_tenant_id_company_id_key UNIQUE (tenant_id, company_id, cost_element_id)
);

ALTER TABLE fin.cost_element_hierarchy ADD CONSTRAINT cost_element_hierarchy_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME fin.cost_element_hierarchy_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE fin.cost_element_hierarchy IS 'Cost Element Hierarchy (Kostenstellenebene). Hierarchical structures for cost elements reporting.';

-- ============================================================================
-- SECTION 11: COMPANY CODE MULTI-CURRENCY (MEDIUM PRIORITY)
-- ============================================================================

-- 11.1 Company Code Multi-Currency Master
CREATE TABLE IF NOT EXISTS fin.company_currency (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    currency_code character(3) NOT NULL,
    currency_name character varying(100) NOT NULL,
    is_base_currency boolean DEFAULT false NOT NULL,
    is_primary_alternative boolean DEFAULT false NOT NULL,
    exchange_rate_maintenance character varying(20) DEFAULT 'MANUAL'::character varying NOT NULL,  -- MANUAL, DATE, TRANSAKTION
    display_rounding ruleburst: numeric(10,4),
    is_active boolean DEFAULT true NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT company_currency_tenant_id_company_id_code_key UNIQUE (tenant_id, company_id, currency_code)
);

ALTER TABLE fin.company_currency ADD CONSTRAINT company_currency_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME fin.company_currency_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE fin.company_currency IS 'Company Code Multi-Currency Master (Währungsbezugsebene). Supports multiple currencies per company code.';

-- 11.2 Exchange Rate Definition
CREATE TABLE IF NOT EXISTS fin.exchange_rate (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    from_currency character(3) NOT NULL,
    to_currency character(3) NOT NULL,
    rate_type character varying(20) DEFAULT 'M'::character varying NOT NULL,  -- M = Spot Rate
    rate_date date NOT NULL,
    mult. factor: numeric(18,6) NOT NULL,
    inverse. factor: numeric(18,6),
    is_heterogeneous boolean DEFAULT false,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT exchange_rate_tenant_id_company_id_currency_code_key UNIQUE (tenant_id, company_id, from_currency, to_currency, rate_type, rate_date)
);

ALTER TABLE fin.exchange_rate ADD CONSTRAINT exchange_rate_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME fin.exchange_rate_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE fin.exchange_rate IS 'Exchange Rate Definitions per currency pair and rate type (bank rate, customer, vendor).';

-- ============================================================================
-- SECTION 12: STATISTICAL KEY FIGURES FOR CO-PA (MEDIUM PRIORITY)
-- ============================================================================

-- (Duplicates Section 4.2 - CO-PA assignment can stay same)
--
-- NOTE: Section 4.2 'fin.statistical_key_figure_assignment' sudah dibuat di V1000
-- Soal direction: This section can be included if you want 'CO-PA LVS' separation
-- But current Section 4.2 supports both internal stats and CO-PA assignment.

-- ToDo option: Re-extract Section 4.2 into separate statement if desired

-- ============================================================================
-- SECTION 13: ASSET CATEGORY / INSURANCE (MEDIUM PRIORITY)
-- ============================================================================

-- 13.1 Asset Category Master
CREATE TABLE IF NOT EXISTS fin.asset_category (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    asset_category_code character varying(20) NOT NULL,
    description text NOT NULL,
    is_active boolean DEFAULT true NOT NULL,
    valuation_class character varying(20),
    asset_price category: character(3),
    is_valuated boolean DEFAULT true,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT asset_category_tenant_id_company_id_code_key UNIQUE (tenant_id, company_id, asset_category_code)
);

ALTER TABLE fin.asset_category ADD CONSTRAINT asset_category_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME fin.asset_category_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE fin.asset_category IS 'Asset Category Master (Werkstoffart breakdown). For FASC entry scheme.';

-- 13.2 Asset Insurance Information
CREATE TABLE IF NOT EXISTS fin.asset_insurance (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    asset_id bigint NOT NULL,
    insurance_provider character varying(100) NOT NULL,
    policy_number character varying(30) NOT NULL,
    coverage_amount numeric(18,4) NOT NULL,
    policy_start_date date NOT NULL,
    policy_end_date date,
    payment_method character varying(20),     -- PREMIUM, ANNUAL, MONTHLY
    premium_amount numeric(18,4),
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT asset_insurance_tenant_id_company_id_key UNIQUE (tenant_id, company_id, asset_id)
);

ALTER TABLE fin.asset_insurance ADD CONSTRAINT asset_insurance_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME fin.asset_insurance_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE fin.asset_insurance IS 'Asset Insurance Information (Anlageversicherung). Tracks insurance per fixed asset.';

-- ============================================================================
-- SECTION 14: VENDOR CONSIGNMENT STOCK (MEDIUM PRIORITY)
-- ============================================================================

-- 14.1 Vendor Consignment Stock Master
CREATE TABLE IF NOT EXISTS pur.vendor_consignment_stock (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    consignment_contract_number character varying(20) NOT NULL,
    supplier_id bigint NOT NULL,
    contract_start_date date NOT NULL,
    contract_end_date date,
    total_quantity numeric(18,4) DEFAULT 0 NOT NULL,
    units: character varying(20) DEFAULT 'PCS'::character varying NOT NULL,
    is_active boolean DEFAULT true NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL
);

ALTER TABLE pur.vendor_consignment_stock ADD CONSTRAINT vendor_consignment_stock_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME pur.vendor_consignment_stock_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE pur.vendor_consignment_stock IS 'Vendor Consignment Stock Master. Controls consignment stock movements with special order types.';

-- 14.2 Consignment Stock Item Detail
CREATE TABLE IF NOT EXISTS pur.vendor_consignment_stock_item (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    consignment_stock_id bigint NOT NULL,
    material_id bigint NOT NULL,
    quantity_on_hand numeric(18,4) DEFAULT 0 NOT NULL,
    units: character varying(20) DEFAULT 'PCS'::character varying NOT NULL,
    unit_price numeric(18,4),
    valid_from_date date,
    valid_through_date date,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT vendor_consignment_stock_item_key UNIQUE (tenant_id, company_id, consignment_stock_id, material_id),
    CONSTRAINT vendor_consignment_stock_item_material_id_fkey FOREIGN KEY (material_id, tenant_id, company_id)
        REFERENCES md.item(id, tenant_id, company_id) ON DELETE CASCADE
);

ALTER TABLE pur.vendor_consignment_stock_item ADD CONSTRAINT vendor_consignment_stock_item_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME pur.vendor_consignment_stock_item_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE pur.vendor_consignment_stock_item IS 'Consignment Stock Items (Konsignationslager). Links consignment contracts to items with physical quantity.';

-- ============================================================================
-- SECTION 15: EXTENDED DOCUMENT TEXTS (LOW PRIORITY)
-- ============================================================================

-- 15.1 Document Header Text
CREATE TABLE IF NOT EXISTS sys.doc_text_header (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    text_type character varying(20) NOT NULL,  -- PO, SO, INVOICE, etc.
    doc_uuid uuid NOT NULL,
    language character(3) NOT NULL,
    text text NOT NULL,
    text_category character varying(20),     -- HEADER
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL
);

ALTER TABLE sys.doc_text_header ADD CONSTRAINT doc_text_header_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME sys.doc_text_header_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE sys.doc_text_header IS 'Document Header Text. Extends doc_text table for header-level text.';

-- 15.2 Document Line Item Text
CREATE TABLE IF NOT EXISTS sys.doc_text_item (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    text_type character varying(20) NOT NULL,  -- PO, SO, INVOICE, etc.
    doc_uuid uuid NOT NULL,
    line_item_identifier character varying(20),  -- e.g., '001-002' or auto-generated ID
    language character(3) NOT NULL,
    text text NOT NULL,
    text_category character varying(20),     -- LINE_ITEM
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL
);

ALTER TABLE sys.doc_text_item ADD CONSTRAINT doc_text_item_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME sys.doc_text_item_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE sys.doc_text_item IS 'Document Line Item Texts. Extends doc_text table for line item-level text.';

-- ============================================================================
-- SECTION 16: FOREIGN TRADE / PARTNER FUNCTIONS (LOW PRIORITY)
-- ============================================================================

-- 16.1 Foreign Trade Partner Functions
CREATE TABLE IF NOT EXISTS sys.foreign_trade_partner_function (
    id bigint NOT NULL,
    tenant_id bigint NOT NULL,
    company_id bigint NOT NULL,
    partner_function_code character varchar(16) NOT NULL,  -- E.g., sold_to, supplied_by, provider, client, consignee
    description text NOT NULL,
    is_agreement_based boolean DEFAULT false NOT NULL,
    escudation_type: character(3),
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT foreign_trade_partner_function_tenant_id_company_id_code_key UNIQUE (tenant_id, company_id, partner_function_code)
);

ALTER TABLE sys.foreign_trade_partner_function ADD CONSTRAINT foreign_trade_partner_function_id_seq GENERATED ALWAYS AS IDENTITY (SEQUENCE NAME sys.foreign_trade_partner_function_id_seq START WITH 1 INCREMENT BY 1);

COMMENT ON TABLE sys.foreign_trade_partner_function IS 'Foreign Trade Partner Functions (Auslandsfunktionen). Defines role codes for international trading.';

-- ============================================================================
-- SECTION 17: VENDOR RETURNS (ENHANCEMENT - MEDIUM PRIORITY)
-- ============================================================================

-- 17.1 Purchase Return Physical Inspection Status
CREATE TABLE IF NOT EXISTS pur.purchase_return_detail (
    source_line_id bigint NOT NULL,
    purchase_return_id bigint NOT NULL,
    check_status character varying(16) DEFAULT 'PENDING'::character varying NOT NULL,
    inspection_quantity numeric(18,4) DEFAULT 0 NOT NULL,
    inspection_notes text,
    checked_by bigint,
    checked_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL
);

COMMENT ON TABLE pur.purchase_return_detail IS 'Purchase Return Physical Inspection. Track material check status per line item.';

-- ============================================================================
-- MIGRATION DROP STATEMENTS (UNCOMMENT FOR ROLLBACK)
-- ============================================================================

-- ============================================================================
-- SECTION 1 - BUSINESS AREA
-- DROP TABLE IF EXISTS fin.business_area CASCADE;
-- DROP TABLE IF EXISTS fin.business_area_assignment CASCADE;

-- ============================================================================
-- SECTION 2 - FUNCTIONAL AREA
-- DROP TABLE IF EXISTS fin.functional_area CASCADE;

-- ============================================================================
-- SECTION 3 - INTERNAL ORDERS
-- DROP TABLE IF EXISTS fin.internal_order CASCADE;

-- ============================================================================
-- SECTION 4 - STATISTICAL KEY FIGURES
-- DROP TABLE IF EXISTS fin.statistical_key_figure CASCADE;
-- DROP TABLE IF EXISTS fin.statistical_key_figure_assignment CASCADE;

-- ============================================================================
-- SECTION 5 - BATCH CLASSIFICATION
-- DROP TABLE IF EXISTS md.batch_characteristic_global CASCADE;
-- DROP TABLE IF EXISTS md.batch_characteristic_value CASCADE;
-- DROP TABLE IF EXISTS md.item_batch_classification CASCADE;

-- ============================================================================
-- SECTION 6 - VENDOR RATING
-- DROP TABLE IF EXISTS pur.vendor_rating_category CASCADE;
-- DROP TABLE IF EXISTS pur.vendor_rating CASCADE;
-- DROP TABLE IF EXISTS pur.vendor_rating_summary CASCADE;

-- ============================================================================
-- SECTION 7 - PURCHASE INFO RECORDS
-- DROP TABLE IF EXISTS pur.purchase_info_record CASCADE;

-- ============================================================================
-- SECTION 8 - MATERIAL SDS
-- DROP TABLE IF EXISTS md.material_safety_data CASCADE;

-- ============================================================================
-- SECTION 9 - DOC TEXTS
-- DROP TABLE IF EXISTS md.item_text CASCADE;
-- DROP TABLE IF EXISTS sys.doc_text CASCADE;

-- ============================================================================
-- SECTION 10 - COST ELEMENT HIERARCHY
-- DROP TABLE IF EXISTS fin.cost_element_hierarchy CASCADE;

-- ============================================================================
-- SECTION 11 - COMPANY CURRENCY
-- DROP TABLE IF EXISTS fin.company_currency CASCADE;
-- DROP TABLE IF EXISTS fin.exchange_rate CASCADE;

-- ============================================================================
-- SECTION 12 - STATISTICAL KEY FIGURES (CO-PA) - DUPLICATE (SKIP)
-- (Section 4.2 already created in V1000)

-- ============================================================================
-- SECTION 13 - ASSET CATEGORY
-- DROP TABLE IF EXISTS fin.asset_category CASCADE;
-- DROP TABLE IF EXISTS fin.asset_insurance CASCADE;

-- ============================================================================
-- SECTION 14 - VENDOR CONSIGNMENT
-- DROP TABLE IF EXISTS pur.vendor_consignment_stock CASCADE;
-- DROP TABLE IF EXISTS pur.vendor_consignment_stock_item CASCADE;

-- ============================================================================
-- SECTION 15 - DOC TEXTS (EXTENDED)
-- DROP TABLE IF EXISTS sys.doc_text_header CASCADE;
-- DROP TABLE IF EXISTS sys.doc_text_item CASCADE;

-- ============================================================================
-- SECTION 16 - FOREIGN TRADE
-- DROP TABLE IF EXISTS sys.foreign_trade_partner_function CASCADE;

-- ============================================================================
-- SECTION 17 - VENDOR RETURNS
-- DROP TABLE IF EXISTS pur.purchase_return_detail CASCADE;
