ALTER TABLE pur.purchase_order_hdr
    ADD COLUMN IF NOT EXISTS po_type VARCHAR(20) NOT NULL DEFAULT 'DIRECT';

UPDATE pur.purchase_order_hdr
SET po_type = 'FROM_PR'
WHERE pr_id IS NOT NULL;

ALTER TABLE pur.purchase_order_hdr
    DROP CONSTRAINT IF EXISTS chk_purchase_order_hdr_po_type,
    ADD CONSTRAINT chk_purchase_order_hdr_po_type CHECK (po_type IN ('DIRECT', 'FROM_PR'));
