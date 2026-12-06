-- V70: Opsi pajak (tax_type) untuk Sales Return: EXCLUDE / INCLUDE / NONE.
-- EXCLUDE = harga baris belum termasuk PPN (PPN 11% ditambahkan)
-- INCLUDE = harga baris sudah termasuk PPN (DPP = total / 1,11)
-- NONE    = tanpa pajak
-- Flyway nonaktif (spring.flyway.enabled=false) - terapkan manual & idempoten:
--   psql -U postgres -d analisakoe -f src/main/resources/db/migration/V70__sales_return_tax_type.sql
ALTER TABLE sal.sales_return_hdr ADD COLUMN IF NOT EXISTS tax_type varchar(20) NOT NULL DEFAULT 'EXCLUDE';
