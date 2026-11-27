-- Stable identity for imported public garments. The Look remains the context boundary;
-- READY cutouts are the only garments exposed as public single-item search results.
ALTER TABLE fashion_reference_garments
    ADD COLUMN source_number VARCHAR(32) NOT NULL DEFAULT '' AFTER cutout_error,
    ADD COLUMN job_id VARCHAR(128) NULL DEFAULT NULL AFTER source_number,
    ADD COLUMN annotation_audit_json JSON NULL AFTER job_id,
    ADD UNIQUE KEY uk_fashion_reference_garment_job_id (job_id);
