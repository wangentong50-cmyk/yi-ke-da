-- Searchable fabric properties already present in the immutable clean annotations.
-- Values are populated only through the identity/SHA-safe fabric backfill gate.
ALTER TABLE fashion_reference_garments
    ADD COLUMN thickness_code VARCHAR(32) NOT NULL DEFAULT '' AFTER leg_shape_code,
    ADD COLUMN breathability_code VARCHAR(32) NOT NULL DEFAULT '' AFTER thickness_code;

CREATE TABLE IF NOT EXISTS fashion_reference_fabric_backfill_batches (
    id BIGINT NOT NULL AUTO_INCREMENT,
    batch_code VARCHAR(160) NOT NULL,
    manifest_sha256 CHAR(64) NOT NULL,
    item_count INT NOT NULL,
    status VARCHAR(24) NOT NULL DEFAULT 'APPLYING',
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    applied_at TIMESTAMP NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_fashion_reference_fabric_backfill_batch (batch_code),
    CONSTRAINT chk_fashion_reference_fabric_backfill_status
        CHECK (status IN ('APPLYING', 'APPLIED', 'VERIFIED', 'FAILED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
