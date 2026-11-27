-- Searchable construction attributes already present in the clean annotation JSON.
-- Values are backfilled only after the Stage 1 identity/SHA preflight succeeds.
ALTER TABLE fashion_reference_garments
    ADD COLUMN sleeve_code VARCHAR(64) NOT NULL DEFAULT '' AFTER length_code,
    ADD COLUMN collar_code VARCHAR(64) NOT NULL DEFAULT '' AFTER sleeve_code,
    ADD COLUMN closure_code VARCHAR(64) NOT NULL DEFAULT '' AFTER collar_code,
    ADD COLUMN leg_shape_code VARCHAR(64) NOT NULL DEFAULT '' AFTER closure_code;

CREATE TABLE IF NOT EXISTS fashion_reference_attribute_backfill_batches (
    id BIGINT NOT NULL AUTO_INCREMENT,
    batch_code VARCHAR(160) NOT NULL,
    manifest_sha256 CHAR(64) NOT NULL,
    item_count INT NOT NULL,
    status VARCHAR(24) NOT NULL DEFAULT 'APPLYING',
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    applied_at TIMESTAMP NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_fashion_reference_attribute_backfill_batch (batch_code),
    CONSTRAINT chk_fashion_reference_attribute_backfill_status
        CHECK (status IN ('APPLYING', 'APPLIED', 'VERIFIED', 'FAILED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
