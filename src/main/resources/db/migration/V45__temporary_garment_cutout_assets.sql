CREATE TABLE temporary_garment_cutout_assets (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    app_user_id BIGINT NOT NULL,
    instance_id VARCHAR(128) NOT NULL,
    reference_id VARCHAR(128) NOT NULL,
    source_asset_id VARCHAR(128) NOT NULL,
    source_asset_version INT NOT NULL,
    source_sha256 VARCHAR(64) NOT NULL,
    result_owner_id VARCHAR(128) NOT NULL,
    result_asset_id VARCHAR(128) NOT NULL,
    result_asset_version INT NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE KEY uq_temporary_cutout_user_reference (app_user_id, reference_id),
    KEY idx_temporary_cutout_expiry (expires_at)
);
