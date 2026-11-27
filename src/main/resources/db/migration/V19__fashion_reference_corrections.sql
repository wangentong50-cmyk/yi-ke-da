-- Versioned, auditable corrections for public reference garments.
-- A correction is applied only after the manifest, clean-dataset SHA and current DB old values pass together.

CREATE TABLE IF NOT EXISTS fashion_reference_correction_batches (
    id BIGINT NOT NULL AUTO_INCREMENT,
    batch_code VARCHAR(160) NOT NULL,
    source_file VARCHAR(1024) NOT NULL DEFAULT '',
    source_sheet VARCHAR(128) NOT NULL DEFAULT '',
    source_range VARCHAR(64) NOT NULL DEFAULT '',
    manifest_sha256 CHAR(64) NOT NULL,
    status VARCHAR(24) NOT NULL DEFAULT 'PROPOSED',
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    applied_at TIMESTAMP NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_fashion_reference_correction_batch_code (batch_code),
    UNIQUE KEY uk_fashion_reference_correction_batch_hash (batch_code, manifest_sha256),
    CONSTRAINT chk_fashion_reference_correction_batch_status
        CHECK (status IN ('PROPOSED', 'APPROVED', 'APPLYING', 'APPLIED', 'VERIFIED', 'ROLLED_BACK', 'FAILED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS fashion_reference_correction_items (
    id BIGINT NOT NULL AUTO_INCREMENT,
    batch_id BIGINT NOT NULL,
    correction_id VARCHAR(160) NOT NULL,
    review_id VARCHAR(64) NOT NULL DEFAULT '',
    job_id VARCHAR(128) NOT NULL,
    reference_look_id BIGINT NOT NULL,
    garment_id BIGINT NOT NULL,
    item_index INT NOT NULL,
    category_code VARCHAR(64) NOT NULL,
    cutout_sha256 CHAR(64) NOT NULL,
    old_values_json JSON NOT NULL,
    new_values_json JSON NOT NULL,
    evidence VARCHAR(1024) NOT NULL DEFAULT '',
    confidence VARCHAR(16) NOT NULL DEFAULT '',
    status VARCHAR(24) NOT NULL DEFAULT 'PROPOSED',
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    applied_at TIMESTAMP NULL,
    rolled_back_at TIMESTAMP NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_fashion_reference_correction_item (batch_id, correction_id),
    KEY idx_fashion_reference_correction_garment (garment_id),
    CONSTRAINT fk_fashion_reference_correction_batch
        FOREIGN KEY (batch_id) REFERENCES fashion_reference_correction_batches(id) ON DELETE CASCADE,
    CONSTRAINT fk_fashion_reference_correction_look
        FOREIGN KEY (reference_look_id) REFERENCES fashion_reference_looks(id) ON DELETE RESTRICT,
    CONSTRAINT chk_fashion_reference_correction_item_status
        CHECK (status IN ('PROPOSED', 'APPROVED', 'APPLIED', 'VERIFIED', 'NEEDS_REVIEW', 'ROLLED_BACK'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
