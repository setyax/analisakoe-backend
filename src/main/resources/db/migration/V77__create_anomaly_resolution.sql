-- V77: Audit Resolution untuk modul Anomaly Detection (SAP Audit Management).
-- Menyimpan tindak lanjut temuan anomali: RESOLVED (sudah diperbaiki)
-- atau FALSE_POSITIVE (temuan salah). Temuan yang tercatat di sini
-- disembunyikan dari daftar aktif AnomalyDetectionService.detectAll().
--
-- Jalankan manual via psql sebagai superuser (Flyway disabled):
--   psql -U postgres -d analisakoe -f V77__create_anomaly_resolution.sql

CREATE TABLE IF NOT EXISTS fin.anomaly_resolution (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id       BIGINT NOT NULL,
    company_id      BIGINT NOT NULL,
    rule_code       VARCHAR(60)  NOT NULL,
    doc_type        VARCHAR(60)  NOT NULL,
    doc_id          BIGINT       NOT NULL,
    doc_no          VARCHAR(50),
    status          VARCHAR(20)  NOT NULL
                    CHECK (status IN ('RESOLVED','FALSE_POSITIVE')),
    resolution_note TEXT,
    resolved_by     BIGINT,
    resolved_at     TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_anomaly_resolution
        UNIQUE (tenant_id, company_id, rule_code, doc_type, doc_id)
);

COMMENT ON TABLE fin.anomaly_resolution IS
    'Audit Resolution temuan Anomaly Detection: temuan berstatus RESOLVED/FALSE_POSITIVE disembunyikan dari daftar aktif.';

-- RLS: baris hanya terlihat untuk tenant/company dari app settings
ALTER TABLE fin.anomaly_resolution ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS anomaly_resolution_tenant_isolation ON fin.anomaly_resolution;
CREATE POLICY anomaly_resolution_tenant_isolation ON fin.anomaly_resolution
    USING (tenant_id = CAST(current_setting('app.tenant_id', TRUE) AS BIGINT)
       AND company_id = CAST(current_setting('app.company_id', TRUE) AS BIGINT));

GRANT SELECT, INSERT, UPDATE, DELETE ON fin.anomaly_resolution TO analisakoe_app;
